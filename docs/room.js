// Комната: MQTT поверх WebSocket, протокол как в Room.java, голос как в Voice.java.
import * as C from './crypto.js';

export const BROKER = 'wss://broker.emqx.io:8084/mqtt';
const LEAD_TRACK = 2500, LEAD_SHORT = 500, MAX_QUEUE = 200, HISTORY_BATCH = 100;

// ---- MQTT 3.1.1, только QoS 0 ----

function packet(header, body) {
  const head = [header];
  let n = body.length;
  do {
    const d = n % 128;
    n = Math.floor(n / 128);
    head.push(n > 0 ? d | 0x80 : d);
  } while (n > 0);
  return C.concat(new Uint8Array(head), body);
}
const str = s => { const b = C.utf8(s); return C.concat(new Uint8Array([b.length >> 8, b.length & 255]), b); };

export class Mqtt {
  constructor(url = BROKER, Socket = globalThis.WebSocket) {
    this.url = url;
    this.Socket = Socket;
    this.pause = 1000;
  }

  start(topic, onMessage, onConnection) {
    Object.assign(this, { topic, onMessage, onConnection });
    this.connect();
    this.pinger = setInterval(() => this.send(new Uint8Array([0xc0, 0])), 25000);
  }

  connect() {
    if (this.closed) return;
    const ws = this.ws = new this.Socket(this.url, 'mqtt');
    ws.binaryType = 'arraybuffer';
    let buffer = new Uint8Array(0);
    ws.onopen = () => {
      const id = 'vmw' + C.hex(C.random(8));
      ws.send(packet(0x10, C.concat(str('MQTT'), new Uint8Array([4, 2, 0, 60]), str(id))));
    };
    ws.onmessage = e => {
      buffer = C.concat(buffer, new Uint8Array(e.data));
      for (;;) {
        let len = 0, mult = 1, i = 1, byte;
        do {
          if (i >= buffer.length) return;
          byte = buffer[i++];
          len += (byte & 127) * mult;
          mult *= 128;
        } while (byte & 128);
        if (len > 1024 * 1024) return ws.close();
        if (buffer.length < i + len) return;
        const first = buffer[0], body = buffer.slice(i, i + len);
        buffer = buffer.slice(i + len);
        const type = first >> 4;
        if (type === 2) {
          if (body[1] !== 0) return ws.close();
          ws.send(packet(0x82, C.concat(new Uint8Array([0, 1]), str(this.topic), new Uint8Array([0]))));
        } else if (type === 9) {
          this.pause = 1000;
          this.ready = true;
          this.onConnection(true);
        } else if (type === 3) {
          const tl = (body[0] << 8) | body[1];
          this.onMessage(body.subarray(2 + tl + (((first >> 1) & 3) > 0 ? 2 : 0)));
        }
      }
    };
    ws.onclose = () => {
      if (ws !== this.ws) return;
      this.ready = false;
      if (this.closed) return;
      this.onConnection(false);
      this.retry = setTimeout(() => this.connect(), this.pause);
      this.pause = Math.min(this.pause * 2, 15000);
    };
  }

  send(data) {
    if (this.ws && this.ws.readyState === 1) this.ws.send(data);
  }

  publish(topic, payload) {
    if (this.ready) this.send(packet(0x30, C.concat(str(topic), payload)));
  }

  /** После сна вкладки соединение могло умереть молча. */
  revive() {
    if (this.closed) return;
    clearTimeout(this.retry);
    const old = this.ws;
    this.ready = false;
    this.connect();
    if (old) old.close();
  }

  close() {
    this.send(new Uint8Array([0xe0, 0]));
    this.closed = true;
    clearInterval(this.pinger);
    clearTimeout(this.retry);
    if (this.ws) this.ws.close();
  }
}

// ---- комната ----

const short = () => C.hex(C.random(4));

export class Room {
  /** opts: host, code, name, id, pub, uid, crypto, mqtt, now(), changed(), chat(messages), history() */
  constructor(opts) {
    Object.assign(this, opts);
    this.people = new Map();
    this.seen = new Map();
    this.talking = new Set();
    this.queue = [];
    this.index = -1;
    this.playing = false;
    this.pos = 0;
    this.at = 0;
    this.seq = 0;
    this.sid = this.host ? short() : '';
    this.lastPublish = 0;
    this.lastHello = 0;
    this.lastFromHost = 0;
    this.connected = false;
    this.members = [];
    this.inbox = Promise.resolve();
    this.outbox = Promise.resolve();
    if (this.host) this.refreshMembers();
  }

  start() {
    this.mqtt.start(this.crypto.topic + (this.host ? '/cmd' : '/state'),
      payload => { this.inbox = this.inbox.then(() => this.receive(payload)).catch(() => {}); },
      up => {
        if (this.closed) return;
        this.connected = up;
        this.lastHello = 0;
        if (up && this.host) this.broadcast();
        this.changed();
      });
    this.timer = setInterval(() => this.tick(), 300);
  }

  async close() {
    if (!this.host && this.connected) this.command(this.msg('bye'));
    await this.outbox;
    this.closed = true;
    clearInterval(this.timer);
    this.mqtt.close();
  }

  get hostOnline() { return this.host || this.now() - this.lastFromHost < 15000; }
  get current() { return this.queue[this.index] || null; }
  position(now = this.now()) { return this.playing ? this.pos + Math.max(0, now - this.at) : this.pos; }
  get currentId() { return this.current ? this.current.qid : ''; }

  play() { this.command(this.msg('play')); }
  pause() { this.command(this.msg('pause')); }
  next() { this.command(this.msg('next', { qid: this.currentId })); }
  prev() { this.command(this.msg('prev', { qid: this.currentId })); }
  seek(to) { this.command(this.msg('seek', { qid: this.currentId, pos: Math.round(to) })); }
  jump(qid) { this.command(this.msg('jump', { qid })); }
  remove(qid) { this.command(this.msg('remove', { qid })); }
  say(body) { this.command(this.msg('chat', { text: body, id: crypto.randomUUID() })); }
  mic(on) { this.command(this.msg('mic', { on })); }

  msg(type, extra = {}) {
    return { type, from: this.id, name: this.name, pub: this.pub, uid: this.uid, ...extra };
  }

  command(c) {
    if (this.host) this.apply(c);
    else this.publish('/cmd', c);
  }

  publish(suffix, o) {
    const data = C.utf8(JSON.stringify(o));
    this.outbox = this.outbox.then(async () => {
      this.mqtt.publish(this.crypto.topic + suffix, await this.crypto.seal(data));
    }).catch(() => {});
  }

  async receive(payload) {
    if (this.closed) return;
    const o = JSON.parse(C.text(await this.crypto.open(payload)));
    if (this.host) return this.apply(o);
    if (o.messages) return this.chat(o.messages);
    if (o.sid === this.sid && o.seq < this.seq) return;
    for (const k of ['sid', 'seq', 'queue', 'index', 'playing', 'pos', 'at', 'members']) this[k] = o[k];
    this.talking = new Set(o.talking);
    this.lastFromHost = this.now();
    this.changed();
  }

  apply(c) {
    const now = this.now(), qid = c.qid || '';
    const find = () => this.queue.findIndex(t => t.qid === qid);
    switch (c.type) {
      case 'hello': {
        const isNew = !this.people.has(c.from);
        if (c.from === this.id || (isNew && this.people.size >= 20)) return;
        this.people.set(c.from, { id: c.from, name: c.name || 'Гость', pub: c.pub || '', uid: c.uid || '' });
        this.seen.set(c.from, now);
        this.refreshMembers();
        if (isNew) {
          this.update();
          this.sendHistory();
        }
        return;
      }
      case 'bye':
        this.drop(c.from);
        this.refreshMembers();
        break;
      case 'chat': {
        const body = String(c.text || '').trim().slice(0, 1000);
        if (!body) return;
        const one = [{ id: c.id, from: c.from || '', uid: c.uid || '', name: c.name || '', text: body, t: now }];
        this.publish('/state', { messages: one });
        this.chat(one);
        return;
      }
      case 'mic':
        if (c.on) {
          if ((c.from !== this.id && !this.people.has(c.from)) || this.talking.has(c.from)) return;
          this.talking.add(c.from);
        } else if (!this.talking.delete(c.from)) return;
        break;
      case 'play':
        if (this.playing || this.index < 0) return;
        if (this.pos >= this.current.dur - 500) this.pos = 0;
        this.playing = true;
        this.at = now + LEAD_SHORT;
        break;
      case 'pause':
        if (!this.playing) return;
        this.pos = this.position();
        this.playing = false;
        break;
      case 'seek':
        if (this.index < 0 || qid !== this.currentId) return;
        this.pos = Math.max(0, Math.min(c.pos, this.current.dur));
        this.at = now + LEAD_SHORT;
        break;
      case 'next':
        if (this.index < 0 || qid !== this.currentId) return;
        if (this.index + 1 < this.queue.length) this.switchTo(this.index + 1);
        else { this.pos = this.current.dur; this.playing = false; }
        break;
      case 'prev':
        if (this.index < 0 || qid !== this.currentId) return;
        this.switchTo(this.position() > 3000 || this.index === 0 ? this.index : this.index - 1);
        break;
      case 'jump':
        if (find() < 0) return;
        this.switchTo(find());
        break;
      case 'remove': {
        const i = find();
        if (i < 0) return;
        this.queue.splice(i, 1);
        if (i < this.index) this.index--;
        else if (i === this.index) {
          if (this.index < this.queue.length) {
            const was = this.playing;
            this.switchTo(this.index);
            this.playing = was;
          } else {
            this.index = this.queue.length - 1;
            this.pos = this.index < 0 ? 0 : this.current.dur;
            this.playing = false;
          }
        }
        break;
      }
      case 'add': {
        const tracks = c.tracks || [];
        const idle = this.index < 0 || (!this.playing && this.index === this.queue.length - 1
          && this.pos >= this.current.dur - 500);
        while (this.queue.length + tracks.length > MAX_QUEUE && this.index > 0) {
          this.queue.shift();
          this.index--;
        }
        const first = this.queue.length;
        for (const t of tracks) {
          if (this.queue.length >= MAX_QUEUE) break;
          this.queue.push({
            qid: short(), id: String(t.id), title: t.title || '', artist: t.artist || '',
            dur: t.dur || 0, cover: t.cover || '', by: c.name || '',
          });
        }
        if (idle && this.queue.length > first) this.switchTo(first);
        break;
      }
      default:
        return;
    }
    this.update();
  }

  switchTo(i) {
    Object.assign(this, { index: i, pos: 0, playing: true, at: this.now() + LEAD_TRACK });
  }

  sendHistory() {
    const all = this.history();
    for (let i = 0; i < all.length; i += HISTORY_BATCH) {
      this.publish('/state', { messages: all.slice(i, i + HISTORY_BATCH) });
    }
  }

  refreshMembers() {
    this.members = [{ id: this.id, name: this.name, pub: this.pub, uid: this.uid }, ...this.people.values()];
  }

  drop(id) {
    this.people.delete(id);
    this.talking.delete(id);
  }

  update() {
    this.seq++;
    this.broadcast();
    this.changed();
  }

  broadcast() {
    this.lastPublish = this.now();
    const { sid, seq, queue, index, playing, members } = this;
    this.publish('/state', {
      sid, seq, queue, index, playing, pos: Math.round(this.pos), at: Math.round(this.at), members,
      talking: [...this.talking],
    });
  }

  tick() {
    const now = this.now();
    if (this.host) {
      if (this.playing && this.current && this.current.dur > 0 && this.position() >= this.current.dur) {
        this.apply(this.msg('next', { qid: this.currentId }));
      }
      let left = false;
      for (const id of [...this.people.keys()]) {
        if (now - (this.seen.get(id) || 0) > 25000) { this.drop(id); left = true; }
      }
      if (left) { this.refreshMembers(); this.update(); }
      else if (now - this.lastPublish > 4000) this.broadcast();
    } else if (this.connected && now - this.lastHello > (this.lastFromHost === 0 ? 2000 : 8000)) {
      this.lastHello = now;
      this.publish('/cmd', this.msg('hello'));
    }
  }
}

// ---- голос: IMA ADPCM, блоки по 100 мс на 16 кГц ----

export const BLOCK = 1600, RATE = 16000;
const INDEX = [-1, -1, -1, -1, 2, 4, 6, 8];
const STEP = [7, 8, 9, 10, 11, 12, 13, 14, 16, 17, 19, 21, 23, 25, 28, 31, 34, 37,
  41, 45, 50, 55, 60, 66, 73, 80, 88, 97, 107, 118, 130, 143, 157, 173, 190, 209, 230, 253, 279,
  307, 337, 371, 408, 449, 494, 544, 598, 658, 724, 796, 876, 963, 1060, 1166, 1282, 1411, 1552,
  1707, 1878, 2066, 2272, 2499, 2749, 3024, 3327, 3660, 4026, 4428, 4871, 5358, 5894, 6484, 7132,
  7845, 8630, 9493, 10442, 11487, 12635, 13899, 15289, 16818, 18500, 20350, 22385, 24623, 27086,
  29794, 32767];

function step(code, s) {
  const size = STEP[s[1]];
  let d = size >> 3;
  if (code & 4) d += size;
  if (code & 2) d += size >> 1;
  if (code & 1) d += size >> 2;
  s[0] = Math.max(-32768, Math.min(32767, s[0] + (code & 8 ? -d : d)));
  s[1] = Math.max(0, Math.min(88, s[1] + INDEX[code & 7]));
}

export function encode(pcm, state) {
  const out = new Uint8Array(3 + pcm.length / 2);
  out[0] = state[0] >> 8;
  out[1] = state[0];
  out[2] = state[1];
  for (let i = 0; i < pcm.length; i++) {
    const size = STEP[state[1]];
    let diff = pcm[i] - state[0], code = 0;
    if (diff < 0) { code = 8; diff = -diff; }
    if (diff >= size) { code |= 4; diff -= size; }
    if (diff >= size >> 1) { code |= 2; diff -= size >> 1; }
    if (diff >= size >> 2) code |= 1;
    step(code, state);
    out[3 + (i >> 1)] |= i % 2 === 0 ? code : code << 4;
  }
  return out;
}

export function decode(data) {
  const state = [((data[0] << 8) | data[1]) << 16 >> 16, Math.min(data[2], 88)];
  const out = new Int16Array((data.length - 3) * 2);
  for (let i = 0; i < out.length; i++) {
    const b = data[3 + (i >> 1)];
    step(i % 2 === 0 ? b & 15 : b >> 4, state);
    out[i] = state[0];
  }
  return out;
}

export class Voice {
  constructor(crypto, mqtt, myId) {
    Object.assign(this, { crypto, mqtt, myId });
    this.ends = new Map(); // когда доиграет очередь каждого говорящего
    this.state = [0, 0];
    mqtt.start(crypto.topic + '/voice', p => this.receive(p).catch(() => {}), () => {});
  }

  /** Вызывать из нажатия: иначе Safari не даст играть звук. */
  unlock() {
    const Context = globalThis.AudioContext || globalThis.webkitAudioContext;
    if (!this.audio && Context) this.audio = new Context();
    if (this.audio && this.audio.state !== 'running') this.audio.resume();
  }

  async receive(payload) {
    const data = await this.crypto.open(payload);
    const n = (data[0] << 8) | data[1];
    const from = C.text(data.subarray(2, 2 + n));
    if (from === this.myId || !this.audio) return;
    const pcm = decode(data.subarray(2 + n));
    if (pcm.length !== BLOCK) return;
    const buffer = this.audio.createBuffer(1, pcm.length, RATE);
    const channel = buffer.getChannelData(0);
    for (let i = 0; i < pcm.length; i++) channel[i] = pcm[i] / 32768;
    const now = this.audio.currentTime;
    let at = this.ends.get(from) || 0;
    if (at < now || at > now + 0.8) at = now + 0.2; // небольшой запас на неровности сети
    const source = this.audio.createBufferSource();
    source.buffer = buffer;
    source.connect(this.audio.destination);
    source.start(at);
    this.ends.set(from, at + buffer.duration);
  }

  async startRecording() {
    this.unlock();
    this.stream = await navigator.mediaDevices.getUserMedia(
      { audio: { echoCancellation: true, noiseSuppression: true, autoGainControl: true } });
    const source = this.audio.createMediaStreamSource(this.stream);
    const node = this.audio.createScriptProcessor(4096, 1, 1);
    const ratio = this.audio.sampleRate / RATE;
    let block = new Int16Array(BLOCK), filled = 0, next = 0, tail = 0;
    let sending = Promise.resolve();
    node.onaudioprocess = e => {
      const input = e.inputBuffer.getChannelData(0);
      for (; next < input.length; next += ratio) {
        // усредняем соседние отсчёты: проще фильтра и без свиста
        let sum = 0, n = 0;
        for (let i = Math.floor(next); i < Math.min(input.length, Math.floor(next + ratio)); i++) { sum += input[i]; n++; }
        block[filled++] = Math.max(-32768, Math.min(32767, Math.round((n ? sum / n : 0) * 32767)));
        if (filled < BLOCK) continue;
        filled = 0;
        let energy = 0;
        for (const s of block) energy += s * s;
        if (Math.sqrt(energy / BLOCK) > 350) tail = 5;
        else if (tail === 0) continue;
        else tail--;
        const id = C.utf8(this.myId);
        const plain = C.concat(new Uint8Array([id.length >> 8, id.length & 255]), id, encode(block, this.state));
        sending = sending.then(async () => {
          this.mqtt.publish(this.crypto.topic + '/voice', await this.crypto.seal(plain));
        }).catch(() => {});
      }
      next -= input.length;
    };
    source.connect(node);
    node.connect(this.audio.destination);
    this.nodes = [source, node];
  }

  stopRecording() {
    if (this.nodes) for (const n of this.nodes) n.disconnect();
    if (this.stream) for (const t of this.stream.getTracks()) t.stop();
    this.nodes = this.stream = null;
  }

  get recording() { return !!this.stream; }

  close() {
    this.stopRecording();
    this.mqtt.close();
    if (this.audio) this.audio.close();
  }
}
