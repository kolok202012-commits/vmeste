// Друзья, переписка и входящие: то же, что Store.java на компьютере. Без DOM.
import * as C from './crypto.js';
import { Cloud, config } from './cloud.js';

const WEEK = 7 * 24 * 60 * 60 * 1000;
const FIELDS = ['name', 'pub', 'uid', 'username', 'push'];
const card = from => Object.fromEntries(FIELDS.map(k => [k, String(from[k] ?? '')]));

export class Sync {
  /** storage: load() и save(data); events: changed() и incoming(message). */
  constructor(storage, events) {
    this.storage = storage;
    this.events = events;
    const d = storage.load() || {};
    this.data = {
      session: d.session || null, friends: d.friends || [], asked: d.asked || [], requests: d.requests || [],
      msg: d.msg || {}, unread: d.unread || {}, friendsSaved: d.friendsSaved || '',
    };
    this.queue = Promise.resolve();
    this.streams = [];
    this.open = ''; // какая переписка сейчас на экране
    this.ready = false;
  }

  get session() { return this.data.session; }
  get cloud() {
    if (!this._cloud && this.session) this._cloud = new Cloud(this.session.uid, this.session.refresh);
    return this._cloud;
  }
  save() { this.storage.save(this.data); }
  changed() { this.save(); this.events.changed(); }

  /** Сетевые задачи по очереди, чтобы не обрабатывать одно письмо дважды. */
  run(task) {
    const next = this.queue.then(task);
    this.queue = next.catch(() => {});
    return next;
  }

  signedIn(session) {
    this.data = { session, friends: [], asked: [], requests: [], msg: {}, unread: {}, friendsSaved: '' };
    this._cloud = null;
    this.save();
  }

  signOut() {
    this.stop();
    this.signedIn(null);
  }

  // ---- друзья ----

  friend(conv) { return this.data.friends.find(f => f.conv === conv) || null; }

  async withConv(list) {
    for (const f of list) if (!f.conv && f.pub) f.conv = 'd:' + await C.idOf(f.pub);
    return list;
  }

  async remember(key, from) {
    const f = card(from);
    f.conv = 'd:' + await C.idOf(f.pub);
    this.data[key] = this.data[key].filter(x => x.pub !== f.pub).concat(f);
    this.changed();
    return f;
  }

  async forget(pub) {
    this.data.friends = this.data.friends.filter(x => x.pub !== pub);
    this.changed();
    await this.run(() => this.backup());
  }

  async addFriend(profile) {
    await this.send(profile, 'friend', '');
    await this.remember('asked', profile);
    await this.run(() => this.backup());
  }

  async accept(request) {
    await this.remember('friends', request);
    this.data.requests = this.data.requests.filter(r => r.pub !== request.pub);
    this.changed();
    await this.send(request, 'accept', '');
    await this.run(() => this.backup());
    this.fetch(); // возможно, уже ждут его сообщения
  }

  decline(request) {
    this.data.requests = this.data.requests.filter(r => r.pub !== request.pub);
    this.changed();
  }

  async publish(to, message) {
    message.uid = this.cloud.uid;
    await this.cloud.send(to.uid, await C.socialSeal(this.session, to.pub, message));
  }

  /** Заявка, ответ на неё или приглашение в комнату. */
  send(to, type, code) {
    return this.publish(to, { type, code, name: this.session.name, username: this.session.username, push: '' });
  }

  // ---- переписка ----

  messages(conv) {
    return Object.values(this.data.msg).filter(m => m.conv === conv).sort((a, b) => a.t - b.t);
  }

  /** Последнее сообщение каждой переписки, новые сверху. */
  chats() {
    const last = new Map();
    for (const m of Object.values(this.data.msg)) {
      if (!last.has(m.conv) || last.get(m.conv).t < m.t) last.set(m.conv, m);
    }
    return [...last.values()].sort((a, b) => b.t - a.t);
  }

  add(m, saved) {
    const key = m.conv + '|' + m.id;
    if (this.data.msg[key]) {
      // копия из облака может нести более поздний статус доставки
      if (saved && this.data.msg[key].state < m.state) { this.data.msg[key].state = m.state; return true; }
      return false;
    }
    this.data.msg[key] = { ...m, saved };
    if (!saved && !m.mine && m.conv !== this.open) this.data.unread[m.conv] = (this.data.unread[m.conv] || 0) + 1;
    return true;
  }

  markRead(conv) {
    if (this.data.unread[conv]) { delete this.data.unread[conv]; this.changed(); }
  }

  state(conv, id, state) {
    const m = this.data.msg[conv + '|' + id];
    if (m && m.state < state) { m.state = state; m.saved = false; }
  }

  async write(friend, body) {
    this.add({
      conv: friend.conv, title: friend.name, id: crypto.randomUUID(), mine: true,
      name: '', sender: '', text: body, t: Date.now(), state: 0,
    }, false);
    this.changed();
    await this.run(() => this.flush());
  }

  async flush() {
    const queued = Object.values(this.data.msg)
      .filter(m => m.mine && m.state === 0 && m.conv.startsWith('d:')).sort((a, b) => a.t - b.t);
    for (const m of queued) {
      const f = this.friend(m.conv);
      if (!f || !f.uid) continue;
      await this.publish(f, { type: 'dm', id: m.id, text: m.text, sent: m.t, name: this.session.name });
      this.state(m.conv, m.id, 1);
      this.changed();
    }
    await this.backup();
  }

  async backup() {
    if (!this.session) return;
    const { vault, uid } = this.session;
    const strip = list => JSON.stringify(list.map(card));
    const friends = strip(this.data.friends), asked = strip(this.data.asked);
    // пока не прочитали список из облака, не перезаписываем его
    if (this.ready && friends + asked !== this.data.friendsSaved) {
      await this.cloud.put('private/' + uid + '/friends', await C.seal(vault, JSON.stringify({ friends, asked })));
      this.data.friendsSaved = friends + asked;
    }
    const batch = {}, done = [];
    for (const m of Object.values(this.data.msg)) {
      if (m.saved) continue;
      const { saved, ...copy } = m;
      const key = C.hex((await C.sha256(C.utf8(m.conv + '|' + m.id))).subarray(0, 16));
      batch[key] = await C.seal(vault, JSON.stringify(copy));
      done.push([m, m.state]);
      if (done.length >= 100) break;
    }
    if (done.length) {
      await this.cloud.patch('private/' + uid + '/history', batch);
      for (const [m, state] of done) if (m.state === state) m.saved = true;
    }
    this.save();
  }

  // ---- приём ----

  async mergeFriends(sealed) {
    const f = JSON.parse(await C.open(this.session.vault, sealed));
    const friends = f.friends || '[]', asked = f.asked || '[]';
    if (friends + asked === this.data.friendsSaved) return false;
    this.data.friends = await this.withConv(JSON.parse(friends));
    this.data.asked = await this.withConv(JSON.parse(asked));
    this.data.friendsSaved = friends + asked;
    return true;
  }

  async mergeHistory(records) {
    let news = false;
    for (const sealed of records) {
      try {
        const m = JSON.parse(await C.open(this.session.vault, sealed));
        news = this.add(m, true) || news;
      } catch { /* повреждённая запись */ }
    }
    return news;
  }

  /** Изменение в private/{uid}: целиком, ветка или одна запись. */
  async merge(path, value) {
    const parts = path.split('/').filter(Boolean);
    let news = false;
    if (!parts.length) {
      for (const [k, v] of Object.entries(value || {})) await this.merge('/' + k, v);
      this.ready = true;
      return;
    }
    if (parts[0] === 'friends' && typeof value === 'string') news = await this.mergeFriends(value);
    else if (parts[0] === 'history' && value) {
      news = await this.mergeHistory(typeof value === 'string' ? [value] : Object.values(value));
    }
    if (news) this.changed();
  }

  /** Разовое чтение всего нужного: при запуске и там, где нет EventSource. */
  async refresh() {
    await this.run(async () => {
      await this.merge('/', await this.cloud.object('private/' + this.session.uid));
      await this.flush();
    });
    await this.fetch();
  }

  fetch() {
    return this.run(async () => {
      if (!this.session || !this.ready) return;
      const c = this.cloud, box = await c.object('inbox/' + c.uid);
      if (!box) return;
      const mail = [];
      for (const [key, entry] of Object.entries(box)) {
        try {
          const msg = await C.socialOpen(this.session, C.unb64(entry.data));
          if (msg.uid !== entry.from) throw new Error('sender');
          mail.push([key, msg]);
        } catch {
          await c.delete('inbox/' + c.uid + '/' + key);
        }
      }
      mail.sort((a, b) => a[1].t - b[1].t);
      for (const [key, msg] of mail) {
        if (await this.handle(msg)) await c.delete('inbox/' + c.uid + '/' + key);
      }
      await this.backup();
    });
  }

  async handle(msg) {
    const conv = 'd:' + await C.idOf(msg.pub);
    if (msg.type !== 'dm' && msg.type !== 'ack') {
      if (msg.type === 'accept' && this.data.asked.some(a => a.pub === msg.pub)) {
        await this.remember('friends', msg);
      } else if (msg.type === 'friend' && !this.friend(conv)) {
        this.data.requests = this.data.requests.filter(r => r.pub !== msg.pub).concat({ ...card(msg), t: msg.t });
      }
      this.events.incoming(msg);
      this.changed();
      return true;
    }
    const f = this.friend(conv);
    if (!f) return Date.now() - msg.t > WEEK;
    if (msg.type === 'ack') {
      this.state(conv, msg.id, 2);
    } else {
      const added = this.add({
        conv, title: f.name, id: msg.id, mine: false, name: f.name, sender: '',
        text: msg.text, t: msg.sent, state: 2,
      }, false);
      if (added) this.events.incoming(msg);
      await this.publish(f, { type: 'ack', id: msg.id });
    }
    this.changed();
    return true;
  }

  async refreshFriends() {
    let news = false;
    for (const f of this.data.friends) {
      if (!f.uid) continue;
      const p = await this.cloud.object('profiles/' + f.uid);
      for (const k of ['name', 'username']) {
        if (p && p[k] && p[k] !== f[k]) { f[k] = p[k]; news = true; }
      }
    }
    if (news) this.changed();
  }

  /** Живые обновления в браузере. */
  async start() {
    this.stop();
    if (!this.session) return;
    const mine = this.generation;
    try {
      await this.refresh();
    } catch {
      this.timer = setTimeout(() => mine === this.generation && this.start(), 5000);
      return;
    }
    if (mine !== this.generation) return;
    await this.listen(mine, 'inbox/' + this.session.uid, () => this.fetch().catch(() => {}));
    await this.listen(mine, 'private/' + this.session.uid,
      (path, value) => this.run(() => this.merge(path, value)).catch(() => {}));
    this.run(() => this.refreshFriends()).catch(() => {});
    this.tick = setInterval(() => {
      this.run(async () => { await this.refreshFriends(); await this.flush(); }).catch(() => {});
      this.fetch().catch(() => {});
    }, 60000);
  }

  async listen(mine, path, change) {
    const again = () => setTimeout(() => mine === this.generation && this.listen(mine, path, change), 5000);
    let url;
    try {
      url = config.db + '/' + path + '.json?auth=' + await this.cloud.token();
    } catch {
      return again();
    }
    if (mine !== this.generation) return;
    const s = new EventSource(url);
    this.streams.push(s);
    const on = e => {
      const d = JSON.parse(e.data);
      if (d) change(d.path, d.data);
    };
    const restart = () => {
      s.close();
      this.streams = this.streams.filter(x => x !== s);
      again();
    };
    s.addEventListener('put', on);
    s.addEventListener('patch', on);
    s.addEventListener('auth_revoked', () => { this.cloud.expires = 0; restart(); });
    s.addEventListener('cancel', restart);
    s.onerror = restart;
  }

  stop() {
    this.generation = (this.generation || 0) + 1;
    clearTimeout(this.timer);
    clearInterval(this.tick);
    for (const s of this.streams) s.close();
    this.streams = [];
  }
}
