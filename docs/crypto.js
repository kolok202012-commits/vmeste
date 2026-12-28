// Шифрование в тех же форматах, что и в приложениях (Cloud.java, Social.java, Crypto.java).
const enc = new TextEncoder(), dec = new TextDecoder();
export const utf8 = s => enc.encode(s);
export const text = b => dec.decode(b);
const subtle = globalThis.crypto.subtle;
export const random = n => globalThis.crypto.getRandomValues(new Uint8Array(n));

export function b64(bytes) {
  let s = '';
  for (let i = 0; i < bytes.length; i += 0x8000) s += String.fromCharCode.apply(null, bytes.subarray(i, i + 0x8000));
  return btoa(s);
}
export const unb64 = s => Uint8Array.from(atob(s), c => c.charCodeAt(0));
export const hex = bytes => Array.from(bytes, b => b.toString(16).padStart(2, '0')).join('');
export function concat(...parts) {
  const out = new Uint8Array(parts.reduce((n, p) => n + p.length, 0));
  let at = 0;
  for (const p of parts) { out.set(p, at); at += p.length; }
  return out;
}
export const sha256 = async data => new Uint8Array(await subtle.digest('SHA-256', data));
const sha1 = async data => new Uint8Array(await subtle.digest('SHA-1', data));

export async function pbkdf2(password, salt, iterations) {
  const base = await subtle.importKey('raw', utf8(password), 'PBKDF2', false, ['deriveBits']);
  return new Uint8Array(await subtle.deriveBits(
    { name: 'PBKDF2', hash: 'SHA-256', salt: utf8(salt), iterations }, base, 256));
}

const aesKey = (raw, use) => subtle.importKey('raw', raw, 'AES-GCM', false, [use]);

/** iv(12) + шифртекст с меткой. */
export async function aesSeal(raw, data) {
  const iv = random(12);
  const out = await subtle.encrypt({ name: 'AES-GCM', iv }, await aesKey(raw, 'encrypt'), data);
  return concat(iv, new Uint8Array(out));
}
export async function aesOpen(raw, data) {
  return new Uint8Array(await subtle.decrypt({ name: 'AES-GCM', iv: data.subarray(0, 12) },
    await aesKey(raw, 'decrypt'), data.subarray(12)));
}

export const sealData = async (vault, data) => b64(await aesSeal(unb64(vault), data));
export const openData = (vault, sealed) => aesOpen(unb64(vault), unb64(sealed));
export const seal = (vault, str) => sealData(vault, utf8(str));
export const open = async (vault, sealed) => text(await openData(vault, sealed));

// ---- RSA ----
// Java по умолчанию берёт OAEP с SHA-256 и MGF1 на SHA-1. WebCrypto так не умеет
// (у него один хэш на всё), поэтому дополнение OAEP считаем сами.

const toBig = bytes => BigInt('0x' + (hex(bytes) || '0'));
function toBytes(n, length) {
  const s = n.toString(16).padStart(length * 2, '0');
  return Uint8Array.from({ length }, (_, i) => parseInt(s.substr(i * 2, 2), 16));
}
function modpow(base, exp, mod) {
  let result = 1n;
  base %= mod;
  const bits = exp.toString(2);
  for (let i = 0; i < bits.length; i++) {
    result = (result * result) % mod;
    if (bits[i] === '1') result = (result * base) % mod;
  }
  return result;
}
const urlBig = s => toBig(unb64(s.replace(/-/g, '+').replace(/_/g, '/') + '==='.slice((s.length + 3) % 4)));

async function mgf1(seed, length) {
  const parts = [];
  for (let i = 0; i * 20 < length; i++) {
    parts.push(await sha1(concat(seed, new Uint8Array([i >>> 24, i >>> 16, i >>> 8, i]))));
  }
  return concat(...parts).subarray(0, length);
}
const xor = (a, b) => a.map((v, i) => v ^ b[i]);

const RSA = { name: 'RSASSA-PKCS1-v1_5', hash: 'SHA-256' };
const importPublic = pub => subtle.importKey('spki', unb64(pub), RSA, true, ['verify']);
const importPrivate = priv => subtle.importKey('pkcs8', unb64(priv), RSA, true, ['sign']);

async function oaepEncrypt(pub, message) {
  const jwk = await subtle.exportKey('jwk', await importPublic(pub));
  const n = urlBig(jwk.n), e = urlBig(jwk.e);
  const k = Math.ceil(n.toString(2).length / 8);
  const db = new Uint8Array(k - 33);
  db.set(await sha256(new Uint8Array(0)), 0);
  db[db.length - message.length - 1] = 1;
  db.set(message, db.length - message.length);
  const seed = random(32);
  const maskedDb = xor(db, await mgf1(seed, db.length));
  const maskedSeed = xor(seed, await mgf1(maskedDb, 32));
  return toBytes(modpow(toBig(concat(new Uint8Array(1), maskedSeed, maskedDb)), e, n), k);
}

async function oaepDecrypt(priv, data) {
  const jwk = await subtle.exportKey('jwk', await importPrivate(priv));
  const [n, p, q, dp, dq, qi] = ['n', 'p', 'q', 'dp', 'dq', 'qi'].map(f => urlBig(jwk[f]));
  const k = Math.ceil(n.toString(2).length / 8);
  const c = toBig(data);
  if (data.length !== k || c >= n) throw new Error('bad message');
  const m1 = modpow(c, dp, p), m2 = modpow(c, dq, q);
  const h = (qi * (((m1 - m2) % p) + p)) % p;
  const em = toBytes(m2 + h * q, k);
  const maskedSeed = em.subarray(1, 33), maskedDb = em.subarray(33);
  const seed = xor(maskedSeed, await mgf1(maskedDb, 32));
  const db = xor(maskedDb, await mgf1(seed, maskedDb.length));
  const hash = await sha256(new Uint8Array(0));
  let i = 32;
  while (i < db.length && db[i] === 0) i++;
  if (em[0] !== 0 || hash.some((v, j) => v !== db[j]) || db[i] !== 1) throw new Error('bad message');
  return db.subarray(i + 1);
}

export async function newKeys() {
  const pair = await subtle.generateKey(
    { ...RSA, modulusLength: 2048, publicExponent: new Uint8Array([1, 0, 1]) }, true, ['sign', 'verify']);
  return {
    pub: b64(new Uint8Array(await subtle.exportKey('spki', pair.publicKey))),
    priv: b64(new Uint8Array(await subtle.exportKey('pkcs8', pair.privateKey))),
  };
}

export const idOf = async pub => hex((await sha256(utf8(pub))).subarray(0, 12));

const u16 = n => new Uint8Array([n >> 8, n & 255]);

/** Письмо, которое прочтёт только получатель, с подписью отправителя. */
export async function socialSeal(me, toPub, message) {
  const json = utf8(JSON.stringify({ ...message, to: await idOf(toPub), pub: me.pub, t: Date.now() }));
  const sig = new Uint8Array(await subtle.sign(RSA, await importPrivate(me.priv), json));
  const key = random(32);
  const body = await aesSeal(key, concat(u16(sig.length), sig, json));
  const wrapped = await oaepEncrypt(toPub, key);
  return concat(u16(wrapped.length), wrapped, body);
}

export async function socialOpen(me, data) {
  const n = (data[0] << 8) | data[1];
  const key = await oaepDecrypt(me.priv, data.subarray(2, 2 + n));
  const plain = await aesOpen(key, data.subarray(2 + n));
  const s = (plain[0] << 8) | plain[1];
  const json = plain.subarray(2 + s);
  const m = JSON.parse(text(json));
  const ok = await subtle.verify(RSA, await importPublic(m.pub), plain.subarray(2, 2 + s), json);
  if (!ok || m.to !== await idOf(me.pub)) throw new Error('bad message');
  return m;
}

// ---- комнаты: gzip + AES-GCM ----

async function pipe(data, stream) {
  return new Uint8Array(await new Response(new Blob([data]).stream().pipeThrough(stream)).arrayBuffer());
}

export async function roomCrypto(code) {
  const raw = await pbkdf2(code, 'vmeste-v1', 60000);
  const topic = 'vmeste1/' + hex(await sha256(concat(utf8('topic:'), raw))).slice(0, 32);
  return {
    topic,
    seal: async data => aesSeal(raw, await pipe(data, new CompressionStream('gzip'))),
    async open(data) {
      const out = await pipe(await aesOpen(raw, data), new DecompressionStream('gzip'));
      if (out.length > 512 * 1024) throw new Error('message too large');
      return out;
    },
  };
}

export function newRoomCode() {
  const abc = 'ABCDEFGHJKLMNPQRSTUVWXYZ23456789';
  return Array.from(random(10), b => abc[b % abc.length]).join('');
}
