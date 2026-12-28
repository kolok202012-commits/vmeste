// Аккаунты и хранилище в Firebase (REST): то же, что Cloud.java, Media.java и Store.java.
import * as C from './crypto.js';

export const config = {
  authUrl: 'https://identitytoolkit.googleapis.com/v1/accounts',
  tokenUrl: 'https://securetoken.googleapis.com/v1/token',
  db: 'https://vmeste-6d648-default-rtdb.europe-west1.firebasedatabase.app',
  apiKey: 'AIzaSyBC9U_2vqGmdlGhY7bl6Q3yhhP6z-YbzYc', // открытый ключ веб-клиента Firebase
};

const EMAIL_TAKEN = 'Эта почта уже зарегистрирована';
const NAME_TAKEN = 'Этот ник уже занят. Если он ваш, нажмите «Войти»';

export class Failure extends Error {
  constructor(code, message) { super(message); this.code = code; }
}

function explain(body, code) {
  if (body.includes('EMAIL_EXISTS')) return EMAIL_TAKEN;
  if (body.includes('INVALID_EMAIL')) return 'Проверьте адрес почты';
  if (/INVALID_LOGIN_CREDENTIALS|INVALID_PASSWORD|EMAIL_NOT_FOUND/.test(body)) return 'Неверный логин или пароль';
  if (body.includes('TOO_MANY_ATTEMPTS')) return 'Слишком много попыток, подождите немного';
  if (body.includes('Permission denied')) return 'База отклонила запрос: проверьте правила в Firebase';
  return 'Ошибка сервера (' + code + ')';
}

async function http(method, url, body, headers) {
  let r;
  try {
    r = await fetch(url, { method, body, headers });
  } catch {
    throw new Failure(0, 'Нет связи с сервером');
  }
  const t = await r.text();
  if (!r.ok) throw new Failure(r.status, explain(t, r.status));
  return t;
}

const json = { 'Content-Type': 'application/json' };

export const validName = n => /^[a-z0-9_]{3,20}$/.test(n);
export const validNewName = n => validName(n) && n.length >= 5;
export const validEmail = e => /^[^@\s]+@[^@\s]+\.[^@\s]+$/.test(e) && !e.endsWith('@vmeste.app');

export class Cloud {
  constructor(uid, refresh, token = '', expires = 0) {
    Object.assign(this, { uid, refresh, idToken: token, expires });
  }

  async token() {
    if (Date.now() < this.expires) return this.idToken;
    const r = JSON.parse(await http('POST', config.tokenUrl + '?key=' + config.apiKey,
      'grant_type=refresh_token&refresh_token=' + encodeURIComponent(this.refresh),
      { 'Content-Type': 'application/x-www-form-urlencoded' }));
    this.idToken = r.id_token;
    this.expires = Date.now() + 50 * 60000;
    return this.idToken;
  }

  async url(path) { return config.db + '/' + path + '.json?auth=' + await this.token(); }
  async get(path) { return JSON.parse(await http('GET', await this.url(path))); }
  async string(path) { const v = await this.get(path); return typeof v === 'string' ? v : ''; }
  async object(path) { const v = await this.get(path); return v && typeof v === 'object' ? v : null; }
  async put(path, value) { await http('PUT', await this.url(path), JSON.stringify(value), json); }
  async patch(path, value) { await http('PATCH', await this.url(path), JSON.stringify(value), json); }
  async delete(path) { await http('DELETE', await this.url(path)); }

  async find(username) {
    if (!validName(username)) return null;
    const id = await this.string('usernames/' + username);
    if (!id) return null;
    const p = await this.object('profiles/' + id);
    return p && { ...p, uid: id };
  }

  async send(toUid, envelope) {
    await this.put('inbox/' + toUid + '/' + this.uid + '-' + crypto.randomUUID(),
      { from: this.uid, data: C.b64(envelope) });
  }

  /** Ключ шифрования переписки: случайный, его читает только владелец. */
  async vault() {
    let key = await this.string('private/' + this.uid + '/vault');
    if (!key) {
      key = C.b64(C.random(32));
      await this.put('private/' + this.uid + '/vault', key);
    }
    return key;
  }

  async updateProfile(name, username, about, avatar) {
    const profile = await this.object('profiles/' + this.uid);
    if (!profile) throw new Failure(400, 'Профиль не найден');
    const old = profile.username;
    if (username !== old) {
      if (!validNewName(username)) throw new Failure(400, 'Юзернейм: от 5 до 20 знаков, латиница, цифры и _');
      const email = await emailOf(old);
      if (!email) throw new Failure(400, 'У старого аккаунта без почты юзернейм менять нельзя: по нему вы входите');
      const owner = await this.string('usernames/' + username), taken = await emailOf(username);
      if ((owner && owner !== this.uid) || (taken && taken !== email)) {
        throw new Failure(400, 'Этот юзернейм уже занят');
      }
      if (!owner) await this.put('usernames/' + username, this.uid);
      if (!taken) await this.put('logins/' + username, email);
    }
    Object.assign(profile, { username, name: name || username, about, avatar });
    await this.put('profiles/' + this.uid, profile);
    if (username !== old) {
      try {
        await this.delete('logins/' + old);
        await this.delete('usernames/' + old);
      } catch { /* прежний ник освободится позже */ }
    }
    return profile;
  }
}

async function enter(method, email, password) {
  const r = JSON.parse(await http('POST', config.authUrl + method + '?key=' + config.apiKey,
    JSON.stringify({ email, password, returnSecureToken: true }), json));
  return new Cloud(r.localId, r.refreshToken, r.idToken, Date.now() + 50 * 60000);
}

export async function emailOf(username) {
  if (!validName(username)) return '';
  const v = JSON.parse(await http('GET', config.db + '/logins/' + username + '.json'));
  return typeof v === 'string' ? v : '';
}

export async function create(email, username, password) {
  if (await emailOf(username)) throw new Failure(400, NAME_TAKEN);
  let c;
  try {
    c = await enter(':signUp', email, password);
  } catch (taken) {
    if (taken.message !== EMAIL_TAKEN) throw taken;
    try {
      c = await enter(':signInWithPassword', email, password);
    } catch {
      throw taken;
    }
  }
  const profile = await c.object('profiles/' + c.uid);
  if (profile && profile.username !== username) throw new Failure(400, EMAIL_TAKEN);
  const owner = await c.string('usernames/' + username);
  if (!owner) await c.put('usernames/' + username, c.uid);
  else if (owner !== c.uid) throw new Failure(400, NAME_TAKEN);
  const vault = await c.vault();
  await c.put('logins/' + username, email);
  return { session: c, vault, username };
}

/** login: почта или ник. Старые аккаунты без почты входят по нику. */
export async function enterBy(login, password) {
  let email = login, username = '';
  if (!login.includes('@')) {
    username = login;
    let rules = null;
    try {
      email = await emailOf(username);
    } catch (f) {
      rules = f;
      email = '';
    }
    if (!email) {
      try {
        const auth = C.b64(await C.pbkdf2(password, 'vmeste-auth:' + username, 120000));
        const vault = C.b64(await C.pbkdf2(password, 'vmeste-vault:' + username, 120000));
        return { session: await enter(':signInWithPassword', username + '@vmeste.app', auth), vault, username };
      } catch (f) {
        throw rules || f;
      }
    }
  }
  const c = await enter(':signInWithPassword', email, password);
  if (!username) {
    const profile = await c.object('profiles/' + c.uid);
    if (!profile) throw new Failure(400, 'Регистрация не завершена: зарегистрируйтесь ещё раз с этой почтой');
    username = profile.username;
  }
  return { session: c, vault: await c.vault(), username };
}

export async function reset(login) {
  const email = login.includes('@') ? login : await emailOf(login);
  if (!email) throw new Failure(400, 'У этого ника нет привязанной почты');
  await http('POST', config.authUrl + ':sendOobCode?key=' + config.apiKey,
    JSON.stringify({ requestType: 'PASSWORD_RESET', email }), { ...json, 'X-Firebase-Locale': 'ru' });
  return email;
}

/** Полный вход: ключи аккаунта и профиль, как Store.signIn. */
export async function signIn({ register, email, login, name, password }) {
  const entry = register ? await create(email, login, password) : await enterBy(login, password);
  const { session, vault, username } = entry;
  const saved = await session.string('private/' + session.uid + '/keys');
  let keys;
  if (saved) {
    keys = JSON.parse(await C.open(vault, saved));
  } else {
    keys = await C.newKeys();
    await session.put('private/' + session.uid + '/keys', await C.seal(vault, JSON.stringify(keys)));
  }
  let profile = await session.object('profiles/' + session.uid);
  if (!profile) {
    if (await session.string('usernames/' + username) !== session.uid) {
      await session.put('usernames/' + username, session.uid);
    }
    profile = { username, name: name || username, pub: keys.pub };
    await session.put('profiles/' + session.uid, profile);
  }
  return {
    uid: session.uid, refresh: session.refresh, vault, username,
    name: profile.name || username, pub: keys.pub, priv: keys.priv,
  };
}

// ---- стикеры, фото, видео, ответы (Media.java) ----

export const STICKERS = ['smile', 'laugh', 'love', 'sad', 'heart', 'music', 'fire', 'sleep'];
export const MAX_BYTES = 8 * 1024 * 1024;
const MARK = '\u2063', REPLY = '\u2064';

export function parseMedia(t) {
  if (t.length < 4 || t[0] !== MARK || t[2] !== ':') return null;
  const p = t.slice(3).split(':'), kind = t[1];
  if (kind === 's') return STICKERS.includes(p[0]) ? { kind, id: p[0], key: '' } : null;
  if ((kind !== 'p' && kind !== 'v') || p.length !== 2 || !/^[a-f0-9]{32}$/.test(p[0])) return null;
  return { kind, id: p[0], key: p[1] };
}
export function split(t) {
  if (t[0] === REPLY) {
    const p = t.slice(1).split(REPLY);
    if (p.length >= 3) return [p[0], p[1], p.slice(2).join(REPLY)];
  }
  return ['', '', t];
}
export function preview(t) {
  t = split(t)[2];
  const m = parseMedia(t);
  if (!m) return t;
  return m.kind === 's' ? 'Стикер' : m.kind === 'p' ? 'Фото' : 'Видео';
}
export function reply(who, quoted, body) {
  let snippet = preview(quoted).replaceAll('\n', ' ').replaceAll(REPLY, ' ');
  if (snippet.length > 80) snippet = snippet.slice(0, 80) + '…';
  return REPLY + who.slice(0, 24).replaceAll(REPLY, ' ') + REPLY + snippet + REPLY + body;
}
export const sticker = name => MARK + 's:' + name;

export async function upload(cloud, video, data) {
  if (data.length > MAX_BYTES) throw new Failure(400, 'Файл больше 8 МБ');
  const key = C.b64(C.random(32)), id = C.hex(C.random(16));
  await http('PUT', await cloud.url('media/' + id) + '&print=silent',
    JSON.stringify(await C.sealData(key, data)), json);
  return MARK + (video ? 'v:' : 'p:') + id + ':' + key;
}
export async function download(cloud, media) {
  const sealed = await cloud.string('media/' + media.id);
  if (!sealed) throw new Failure(404, 'Файл не найден');
  return C.openData(media.key, sealed);
}
