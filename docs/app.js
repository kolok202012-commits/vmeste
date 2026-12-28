import * as C from './crypto.js';
import * as F from './cloud.js';
import { Sync } from './sync.js';
import { Room, Mqtt, Voice } from './room.js';

const root = document.getElementById('app');

/** h('div.card', {onclick}, дети): чужой текст попадает только в textContent. */
function h(spec, props, ...children) {
  if (props instanceof Node || typeof props !== 'object' || Array.isArray(props)) {
    if (props !== undefined) children.unshift(props);
    props = {};
  }
  const [tag, ...classes] = spec.split('.');
  const e = document.createElement(tag || 'div');
  if (classes.length) e.className = classes.join(' ');
  for (const [k, v] of Object.entries(props || {})) {
    if (k in e && k !== 'list') e[k] = v;
    else e.setAttribute(k, v);
  }
  for (const c of children.flat()) if (c !== null && c !== undefined && c !== false) e.append(c);
  return e;
}

const ICONS = {
  play: 'M8 5v14l11-7z', pause: 'M7 5h4v14H7zM13 5h4v14h-4z', next: 'M6 6l9 6-9 6zM16 6h2v12h-2z',
  prev: 'M18 6l-9 6 9 6zM6 6h2v12H6z', back: 'M15.5 4.5L8 12l7.5 7.5 1.5-1.5-6-6 6-6z', send: 'M3 20l18-8L3 4v6l12 2-12 2z',
  mic: 'M12 15a3 3 0 003-3V6a3 3 0 00-6 0v6a3 3 0 003 3zm6-3h-2a4 4 0 01-8 0H6a6 6 0 005 5.9V21h2v-3.1A6 6 0 0018 12z',
  clip: 'M16.5 6v11a4.5 4.5 0 01-9 0V5a3 3 0 016 0v10.5a1.5 1.5 0 01-3 0V6H9v9.5a3 3 0 006 0V5a4.5 4.5 0 00-9 0v12a6 6 0 0012 0V6z',
  smile: 'M12 2a10 10 0 100 20 10 10 0 000-20zm0 18a8 8 0 110-16 8 8 0 010 16zm-3.5-9a1.5 1.5 0 100-3 1.5 1.5 0 000 3zm7 0a1.5 1.5 0 100-3 1.5 1.5 0 000 3zM12 17.5a5.5 5.5 0 005-3.5H7a5.5 5.5 0 005 3.5z',
  room: 'M12 3v10.55A4 4 0 1014 17V7h4V3z', chat: 'M4 4h16a2 2 0 012 2v10a2 2 0 01-2 2H8l-5 4V6a2 2 0 011-2z',
  friends: 'M9 11a4 4 0 100-8 4 4 0 000 8zm0 2c-3 0-8 1.5-8 4.5V21h16v-3.500c0-3-5-4.500-8-4.500zm8-2a3.500 3.500 0 100-7 3.500 3.500 0 000 7zm1 2c-.400 0-.900 0-1.400.100 1.500 1.100 2.400 2.500 2.400 4.400V21h4v-3.200c0-2.600-3-4.800-5-4.800z',
  me: 'M12 12a5 5 0 100-10 5 5 0 000 10zm0 2c-4 0-9 2-9 5v3h18v-3c0-3-5-5-9-5z', close: 'M6 5l6 6 6-6 1 1-6 6 6 6-1 1-6-6-6 6-1-1 6-6-6-6z',
};
function icon(name) {
  const s = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
  s.setAttribute('viewBox', '0 0 24 24');
  s.setAttribute('aria-hidden', 'true');
  const p = document.createElementNS(s.namespaceURI, 'path');
  p.setAttribute('d', ICONS[name]);
  s.append(p);
  return s;
}
const iconButton = (name, label, onclick, cls = '') =>
  h('button.icon' + cls, { type: 'button', ariaLabel: label, onclick }, icon(name));

let toastTimer;
function toast(message) {
  document.querySelector('.toast')?.remove();
  const t = h('div.toast', { role: 'status' }, message);
  document.body.append(t);
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => t.remove(), 3500);
}

/** Выполняет действие с кнопки; ошибку показывает, двойное нажатие не пропускает. */
async function busy(button, task) {
  if (button.disabled) return;
  button.disabled = true;
  try {
    await task();
  } catch (e) {
    toast(e.message || 'Не получилось');
  } finally {
    button.disabled = false;
  }
}

const store = {
  load() {
    try { return JSON.parse(localStorage.getItem('vmeste')); } catch { return null; }
  },
  save(data) {
    try {
      localStorage.setItem('vmeste', JSON.stringify(data));
    } catch {
      // не поместилась переписка: она есть в облаке
      try {
        const msg = Object.fromEntries(Object.entries(data.msg).filter(([, m]) => !m.saved));
        localStorage.setItem('vmeste', JSON.stringify({ ...data, msg }));
      } catch { /* приватный режим */ }
    }
  },
};

function deviceId() {
  let id = '';
  try { id = localStorage.getItem('vmeste-device') || ''; } catch { }
  if (!id) {
    id = 'web' + C.hex(C.random(8));
    try { localStorage.setItem('vmeste-device', id); } catch { }
  }
  return id;
}

const sync = new Sync(store, { changed: () => refresh(), incoming: m => incoming(m) });
let tab = 'room';
let chat = null; // открытая переписка: {conv, title, node, list, replyTo}
let room = null, voice = null, clockOffset = 0;

// ---- профили и файлы ----

const profiles = new Map(), files = new Map();
function profileOf(uid) {
  if (!profiles.has(uid)) {
    profiles.set(uid, sync.cloud.object('profiles/' + uid).catch(() => { profiles.delete(uid); return null; }));
  }
  return profiles.get(uid);
}

function avatar(uid, name, size = '') {
  const a = h('span.avatar' + size, (name || '?').trim().charAt(0).toUpperCase());
  if (uid) {
    profileOf(uid).then(p => {
      if (p?.avatar) a.replaceChildren(h('img', { src: 'data:image/jpeg;base64,' + p.avatar, alt: '' }));
    });
  }
  return a;
}

function fileUrl(media) {
  if (!files.has(media.id)) {
    files.set(media.id, F.download(sync.cloud, media)
      .then(bytes => URL.createObjectURL(new Blob([bytes], { type: media.kind === 'p' ? 'image/jpeg' : 'video/mp4' })))
      .catch(e => { files.delete(media.id); throw e; }));
  }
  return files.get(media.id);
}

// ---- окно снизу ----

function sheet(title, ...children) {
  const close = () => back.remove();
  const back = h('div.backdrop', { onclick: e => e.target === back && close() },
    h('div.sheet', { role: 'dialog', ariaLabel: title },
      h('div.sheet-head', h('h2', title), iconButton('close', 'Закрыть', close)),
      children));
  document.body.append(back);
  return close;
}

async function showProfile(person) {
  const body = h('div.stack', h('p.muted', 'Загружаю…'));
  const close = sheet(person.name || 'Профиль', body);
  const p = person.uid ? await profileOf(person.uid) : null;
  if (!p) return body.replaceChildren(h('p.muted', 'У этого человека нет аккаунта.'));
  const me = person.uid === sync.session.uid;
  const friend = sync.data.friends.find(f => f.uid === person.uid);
  const asked = sync.data.asked.find(f => f.uid === person.uid);
  const actions = [];
  if (friend) {
    actions.push(h('button.primary', { onclick: () => { close(); openChat(friend.conv, p.name); } }, 'Написать'));
    actions.push(h('button.quiet', {
      onclick: () => {
        if (!confirm('Удалить из друзей?')) return;
        sync.forget(friend.pub).catch(e => toast(e.message));
        close();
      },
    }, 'Удалить из друзей'));
  } else if (!me) {
    const b = h('button.primary', {
      disabled: !!asked,
      onclick: () => busy(b, async () => {
        await sync.addFriend({ ...p, uid: person.uid, push: '' });
        b.textContent = 'Заявка отправлена';
        setTimeout(() => { b.disabled = true; });
      }),
    }, asked ? 'Заявка отправлена' : 'Добавить в друзья');
    actions.push(b);
  }
  body.replaceChildren(
    h('div.hero', avatar(person.uid, p.name, '.big'), h('h3', p.name), h('p.muted', '@' + p.username),
      p.about ? h('p', p.about) : null),
    ...actions);
}

// ---- вход ----

function authScreen(mode = 'login') {
  const field = (label, props) => h('label.field', h('span', label), h('input', { autocapitalize: 'off', autocorrect: 'off', spellcheck: false, ...props }));
  const login = field(mode === 'register' ? 'Почта' : 'Почта или юзернейм',
    { name: 'login', type: mode === 'register' ? 'email' : 'text', autocomplete: mode === 'register' ? 'email' : 'username' });
  const username = field('Юзернейм (от 5 знаков)', { name: 'username', maxLength: 20 });
  const name = field('Имя', { name: 'name', maxLength: 30, autocapitalize: 'words' });
  const password = field('Пароль', { name: 'password', type: 'password', autocomplete: mode === 'register' ? 'new-password' : 'current-password' });
  const value = f => f.querySelector('input').value.trim();

  const submit = h('button.primary', { type: 'submit' },
    mode === 'register' ? 'Зарегистрироваться' : mode === 'reset' ? 'Прислать ссылку' : 'Войти');
  const form = h('form.stack', {
    onsubmit: e => {
      e.preventDefault();
      busy(submit, async () => {
        const who = value(login), pass = password.querySelector('input').value;
        if (!who) throw new Error('Заполните первое поле');
        if (mode === 'reset') {
          const email = await F.reset(who.includes('@') ? who : who.toLowerCase());
          toast('Ссылка отправлена на ' + email.replace(/^(.).*(@.*)$/, '$1***$2') + '. Проверьте и «Спам».');
          return;
        }
        const nick = value(username).toLowerCase();
        if (mode === 'register') {
          if (!F.validEmail(who)) throw new Error('Проверьте адрес почты');
          if (!F.validNewName(nick)) throw new Error('Юзернейм: от 5 до 20 знаков, латиница, цифры и _');
        }
        if (pass.length < 6) throw new Error('Пароль: не меньше 6 знаков');
        submit.textContent = 'Подождите…';
        try {
          const session = await F.signIn({
            register: mode === 'register', email: who, name: value(name), password: pass,
            login: mode === 'register' ? nick : who.includes('@') ? who : who.toLowerCase(),
          });
          sync.signedIn(session);
          started();
        } finally {
          submit.textContent = mode === 'register' ? 'Зарегистрироваться' : 'Войти';
        }
      });
    },
  }, login, mode === 'register' ? [username, name] : null, mode === 'reset' ? null : password, submit);

  const link = (label, to) => h('button.link', { type: 'button', onclick: () => authScreen(to) }, label);
  root.replaceChildren(h('main.auth',
    h('img.logo', { src: 'icon-180.png', alt: '' }),
    h('h1', 'Вместе'),
    h('p.muted', mode === 'reset' ? 'Новый пароль придёт ссылкой на почту' : 'Чаты и общие комнаты с друзьями'),
    h('div.card', form),
    mode === 'login' ? [link('Создать аккаунт', 'register'), link('Забыли пароль?', 'reset')] : link('Уже есть аккаунт: войти', 'login')));
}

// ---- главные разделы ----

const TABS = [['room', 'Комната'], ['chat', 'Чаты'], ['friends', 'Друзья'], ['me', 'Профиль']];
let view, nav;

function mainScreen() {
  view = h('main.view');
  nav = h('nav.tabs', TABS.map(([id, label]) => h('button', {
    type: 'button', onclick: () => { tab = id; draw(); view.scrollTop = 0; },
  }, icon(id), h('span', label), h('i.badge', { hidden: true }))));
  root.replaceChildren(view, nav);
  draw();
}

function badges() {
  const unread = Object.values(sync.data.unread).reduce((a, b) => a + b, 0);
  const counts = [0, unread, sync.data.requests.length, 0];
  [...nav.children].forEach((b, i) => {
    b.classList.toggle('on', TABS[i][0] === tab);
    const badge = b.querySelector('.badge');
    badge.hidden = !counts[i];
    badge.textContent = counts[i];
  });
}

function draw() {
  if (!view) return;
  badges();
  ({ room: drawRoom, chat: drawChats, friends: drawFriends, me: drawMe })[tab]();
}

/** Перерисовка после новых данных; поля ввода не трогаем, пока в них пишут. */
function refresh() {
  if (!sync.session || !view) return;
  if (chat) drawMessages();
  if (view.contains(document.activeElement) && document.activeElement.matches('input, textarea')) return badges();
  if (tab === 'me') return badges();
  draw();
}

const head = title => h('header', h('h1', title));
const row = (lead, title, sub, onclick, tail) => h('button.row', { type: 'button', onclick },
  lead, h('span.grow', h('b', title), sub ? h('small', sub) : null), tail);
const time = t => {
  const d = new Date(t), today = new Date().toDateString() === d.toDateString();
  return today ? d.toLocaleTimeString('ru', { hour: '2-digit', minute: '2-digit' })
    : d.toLocaleDateString('ru', { day: 'numeric', month: 'short' });
};

function drawChats() {
  const chats = sync.chats().map(m => {
    const friend = sync.friend(m.conv);
    const title = friend?.name || m.title;
    const unread = sync.data.unread[m.conv];
    return row(avatar(friend?.uid, title), title, (m.mine ? 'Вы: ' : '') + F.preview(m.text),
      () => openChat(m.conv, title),
      h('span.meta', time(m.t), unread ? h('i.count', String(unread)) : null));
  });
  view.replaceChildren(head('Чаты'),
    chats.length ? h('div.list', chats) : h('p.empty', 'Пока пусто. Добавьте друга во вкладке «Друзья» и напишите ему.'));
}

let found = '';
function drawFriends() {
  const input = h('input', { placeholder: 'Юзернейм друга', value: found, autocapitalize: 'off', autocorrect: 'off', maxLength: 20, ariaLabel: 'Юзернейм друга' });
  const go = h('button.primary.narrow', { type: 'submit' }, 'Найти');
  const search = h('form.search', {
    onsubmit: e => {
      e.preventDefault();
      busy(go, async () => {
        found = input.value.trim().replace(/^@/, '').toLowerCase();
        const p = await sync.cloud.find(found);
        if (!p) throw new Error('Такого юзернейма нет');
        profiles.delete(p.uid);
        input.blur();
        showProfile(p);
      });
    },
  }, input, go);

  const requests = sync.data.requests.map(r => {
    const yes = h('button.primary.narrow', {
      type: 'button', onclick: () => busy(yes, () => sync.accept(r)),
    }, 'Принять');
    return h('div.row', avatar(r.uid, r.name), h('span.grow', h('b', r.name), h('small', '@' + r.username)),
      yes, iconButton('close', 'Отклонить', () => sync.decline(r)));
  });
  const friends = sync.data.friends.map(f =>
    row(avatar(f.uid, f.name), f.name, f.username ? '@' + f.username : '', () => showProfile(f)));

  view.replaceChildren(head('Друзья'), search,
    requests.length ? h('section', h('h2', 'Заявки'), h('div.list', requests)) : '',
    friends.length ? h('section', h('h2', 'Мои друзья'), h('div.list', friends))
      : h('p.empty', 'Найдите друга по юзернейму. Ваш: @' + sync.session.username));
}

/** Квадратный JPEG или уменьшенная копия фото. */
async function shrink(file, side, square) {
  const url = URL.createObjectURL(file);
  try {
    const img = new Image();
    img.src = url;
    await img.decode();
    let sx = 0, sy = 0, sw = img.naturalWidth, sh = img.naturalHeight;
    if (square) {
      sx = (sw - Math.min(sw, sh)) / 2;
      sy = (sh - Math.min(sw, sh)) / 2;
      sw = sh = Math.min(sw, sh);
    }
    const scale = Math.min(1, side / Math.max(sw, sh));
    const canvas = h('canvas', { width: Math.round(sw * scale), height: Math.round(sh * scale) });
    canvas.getContext('2d').drawImage(img, sx, sy, sw, sh, 0, 0, canvas.width, canvas.height);
    return canvas.toDataURL('image/jpeg', 0.82);
  } finally {
    URL.revokeObjectURL(url);
  }
}

async function drawMe() {
  view.replaceChildren(head('Профиль'), h('p.empty', 'Загружаю…'));
  let p;
  try {
    p = await sync.cloud.object('profiles/' + sync.session.uid);
  } catch (e) {
    p = null;
    toast(e.message);
  }
  if (tab !== 'me') return;
  if (!p) return view.replaceChildren(head('Профиль'), h('button.quiet', { onclick: drawMe }, 'Повторить'));
  let picture = p.avatar || '';
  const face = h('span.avatar.big');
  const showFace = () => face.replaceChildren(picture
    ? h('img', { src: 'data:image/jpeg;base64,' + picture, alt: '' }) : p.name.charAt(0).toUpperCase());
  showFace();
  const pick = h('input', {
    type: 'file', accept: 'image/*', hidden: true,
    onchange: async () => {
      if (!pick.files[0]) return;
      try {
        picture = (await shrink(pick.files[0], 160, true)).split(',')[1];
        showFace();
        toast('Нажмите «Сохранить»');
      } catch {
        toast('Не получилось открыть картинку');
      }
    },
  });
  const field = (label, value, max) => h('label.field', h('span', label), h('input', { value, maxLength: max }));
  const name = field('Имя', p.name, 30), username = field('Юзернейм', p.username, 20), about = field('О себе', p.about || '', 120);
  const value = f => f.querySelector('input').value.trim();
  const save = h('button.primary', {
    type: 'button',
    onclick: () => busy(save, async () => {
      const next = await sync.cloud.updateProfile(value(name), value(username).toLowerCase(), value(about), picture);
      Object.assign(sync.session, { name: next.name, username: next.username });
      profiles.delete(sync.session.uid);
      sync.save();
      toast('Сохранено');
    }),
  }, 'Сохранить');
  view.replaceChildren(head('Профиль'),
    h('div.hero', face, h('button.link', { type: 'button', onclick: () => pick.click() }, 'Сменить фото'), pick),
    h('div.card.stack', name, username, about, save),
    navigator.standalone === false
      ? h('p.empty', 'Чтобы открывать как приложение: «Поделиться» → «На экран Домой».') : '',
    h('button.quiet.danger', {
      type: 'button',
      onclick: async () => {
        if (!confirm('Выйти из аккаунта?')) return;
        await leaveRoom();
        sync.signOut();
        try { localStorage.removeItem('vmeste'); } catch { }
        location.reload();
      },
    }, 'Выйти из аккаунта'));
}

// ---- переписка ----

function openChat(conv, title) {
  closeChat();
  const list = h('div.messages');
  const quote = h('div.replying', { hidden: true });
  const input = h('textarea', { rows: 1, placeholder: 'Сообщение', maxLength: 1000, ariaLabel: 'Сообщение' });
  const pickerBar = h('div.stickers', { hidden: true }, F.STICKERS.map(s => h('button', {
    type: 'button', ariaLabel: 'Стикер ' + s,
    onclick: () => { pickerBar.hidden = true; deliver(F.sticker(s)); },
  }, h('img', { src: 'stickers/' + s + '.png', alt: '' }))));
  const file = h('input', {
    type: 'file', accept: 'image/*,video/*', hidden: true,
    onchange: () => busy(attach, async () => {
      const f = file.files[0];
      file.value = '';
      if (!f) return;
      const video = f.type.startsWith('video/');
      if (video && f.size > F.MAX_BYTES) throw new Error('Видео больше 8 МБ');
      toast('Отправляю…');
      const bytes = video ? new Uint8Array(await f.arrayBuffer()) : C.unb64((await shrink(f, 1280)).split(',')[1]);
      await deliver(await F.upload(sync.cloud, video, bytes));
    }),
  });
  const attach = iconButton('clip', 'Фото или видео', () => file.click());
  const send = iconButton('send', 'Отправить', null, '.accent');
  send.type = 'submit';
  const form = h('form.composer', {
    onsubmit: e => {
      e.preventDefault();
      const body = input.value.trim();
      if (!body) return;
      input.value = '';
      deliver(body);
      input.focus();
    },
  }, attach, iconButton('smile', 'Стикеры', () => { pickerBar.hidden = !pickerBar.hidden; }), input, send, file);

  const node = h('div.chat',
    h('header', iconButton('back', 'Назад', closeChat),
      h('h1', title)),
    list, quote, pickerBar, form);
  chat = { conv, title, node, list, quote, replyTo: null, drawn: '' };
  sync.open = conv;
  document.body.append(node);
  if (conv.startsWith('r:') && (!room || 'r:' + room.code !== conv)) {
    // старую комнату можно только читать
    form.hidden = true;
  }
  sync.markRead(conv);
  drawMessages();
}

function closeChat() {
  chat?.node.remove();
  chat = null;
  sync.open = '';
}

async function deliver(body) {
  if (!chat) return;
  const { conv, replyTo } = chat;
  if (replyTo) {
    body = F.reply(replyTo.mine ? sync.session.name : replyTo.name, replyTo.text, body);
    setReply(null);
  }
  try {
    if (conv.startsWith('r:')) {
      if (!room || 'r:' + room.code !== conv || !room.connected) throw new Error('Нет связи с комнатой');
      room.say(body);
    } else {
      const friend = sync.friend(conv);
      if (!friend) throw new Error('Вы больше не друзья');
      await sync.write(friend, body);
    }
  } catch (e) {
    toast(e.message);
  }
}

function setReply(message) {
  chat.replyTo = message;
  chat.quote.hidden = !message;
  if (!message) return;
  chat.quote.replaceChildren(
    h('span.grow', h('b', message.mine ? sync.session.name : message.name), h('small', F.preview(message.text))),
    iconButton('close', 'Не отвечать', () => setReply(null)));
}

function swipeToReply(node, message) {
  let x = 0, y = 0, dx = 0;
  node.addEventListener('touchstart', e => { x = e.touches[0].clientX; y = e.touches[0].clientY; dx = 0; }, { passive: true });
  node.addEventListener('touchmove', e => {
    const mx = e.touches[0].clientX - x, my = e.touches[0].clientY - y;
    if (mx > 0 || Math.abs(my) > Math.abs(mx)) return;
    dx = Math.max(mx, -80);
    node.style.transform = `translateX(${dx}px)`;
  }, { passive: true });
  node.addEventListener('touchend', () => {
    node.style.transform = '';
    if (dx < -50) setReply(message);
  });
  node.addEventListener('dblclick', () => setReply(message));
}

function bubble(m) {
  const [who, quoted, body] = F.split(m.text);
  const media = F.parseMedia(body);
  let content;
  if (!media) content = h('p', body);
  else if (media.kind === 's') content = h('img.sticker', { src: 'stickers/' + media.id + '.png', alt: 'Стикер' });
  else {
    content = h('button.media', { type: 'button' }, media.kind === 'p' ? 'Загружаю фото…' : '▶ Видео');
    const show = () => fileUrl(media).then(url => {
      content.replaceWith(media.kind === 'p'
        ? h('img.photo', { src: url, alt: 'Фото', onclick: () => sheet('Фото', h('img.full', { src: url, alt: 'Фото' })) })
        : h('video.photo', { src: url, controls: true, playsInline: true, autoplay: true }));
    }).catch(e => { content.textContent = e.message; });
    content.onclick = () => { content.textContent = 'Загружаю…'; show(); };
    if (media.kind === 'p') show();
  }
  const room_ = m.conv.startsWith('r:') && !m.mine;
  const uid = m.sender.split('|')[1] || '';
  const node = h('div.message' + (m.mine ? '.mine' : ''),
    room_ ? h('button.who', { type: 'button', ariaLabel: m.name, onclick: () => showProfile({ uid, name: m.name }) }, avatar(uid, m.name, '.small')) : null,
    h('div.bubble' + (media?.kind === 's' ? '.bare' : ''),
      room_ ? h('b.author', m.name) : null,
      who || quoted ? h('div.quote', h('b', who), h('small', quoted)) : null,
      content,
      h('small.when', time(m.t), m.mine && m.conv.startsWith('d:') ? ['  ', ['◷', '✓', '✓✓'][m.state]] : null)));
  swipeToReply(node, m);
  return node;
}

function drawMessages() {
  const all = sync.messages(chat.conv);
  const key = all.map(m => m.id + m.state).join();
  if (key === chat.drawn) return;
  const atBottom = !chat.drawn || chat.list.scrollHeight - chat.list.scrollTop - chat.list.clientHeight < 120;
  chat.drawn = key;
  chat.list.replaceChildren(...all.map(bubble));
  if (atBottom) chat.list.scrollTop = chat.list.scrollHeight;
  if (sync.data.unread[chat.conv]) sync.markRead(chat.conv);
}

function incoming(m) {
  if (m.type === 'invite') {
    const friend = sync.data.friends.find(f => f.pub === m.pub);
    if (friend && Date.now() - m.t < 3 * 60 * 60 * 1000 && room?.code !== m.code) {
      const close = sheet(friend.name, h('p', 'Приглашает слушать вместе'),
        h('button.primary', { onclick: () => { close(); joinRoom(m.code, false); } }, 'Войти в комнату'));
    }
  } else if (m.type === 'friend') toast(m.name + ' хочет добавить вас в друзья');
  else if (m.type === 'accept') toast(m.name + ' теперь у вас в друзьях');
  else if (m.type === 'dm') {
    const friend = sync.data.friends.find(f => f.pub === m.pub);
    if (friend && chat?.conv !== friend.conv) toast(friend.name + ': ' + F.preview(m.text));
  }
}

// ---- комната ----

/** Часы комнаты сверяем по серверу Firebase. */
async function syncClock() {
  let best = Infinity;
  for (let i = 0; i < 3; i++) {
    const path = 'private/' + sync.session.uid + '/clock';
    await sync.cloud.token();
    const url = await sync.cloud.url(path);
    const start = Date.now();
    const r = await fetch(url, { method: 'PUT', body: '{".sv":"timestamp"}' });
    if (!r.ok) return;
    const server = await r.json(), end = Date.now();
    if (end - start < best) {
      best = end - start;
      clockOffset = server - (start + end) / 2;
    }
  }
}

let joining = false;
async function joinRoom(code, host) {
  if (joining) return;
  joining = true;
  // звук в Safari можно включить только прямо из нажатия
  const context = new (window.AudioContext || window.webkitAudioContext)();
  context.resume();
  try {
    await leaveRoom();
    await syncClock().catch(() => {});
    const crypto_ = await C.roomCrypto(code);
    const id = deviceId(), conv = 'r:' + code;
    room = new Room({
      host, code, id, name: sync.session.name, pub: sync.session.pub, uid: sync.session.uid,
      crypto: crypto_, mqtt: new Mqtt(), now: () => Math.round(Date.now() + clockOffset),
      changed: () => roomChanged(),
      chat: messages => saveRoomChat(conv, code, id, messages),
      history: () => sync.messages(conv).map(m => {
        const [from, uid = ''] = m.sender.split('|');
        return { id: m.id, from, uid, name: m.name, text: m.text, t: m.t };
      }),
    });
    voice = new Voice(crypto_, new Mqtt(), id);
    voice.audio = context;
    room.start();
    tab = 'room';
    closeChat();
    draw();
  } catch (e) {
    context.close();
    toast(e.message);
  } finally {
    joining = false;
  }
}

async function leaveRoom() {
  if (!room) return;
  const old = room, mic = voice;
  room = voice = null;
  if (mic.recording) old.mic(false);
  await old.close();
  mic.close();
}

function saveRoomChat(conv, code, myId, messages) {
  let news = false;
  for (const m of messages) {
    const mine = m.from === myId || (!!m.uid && m.uid === sync.session.uid);
    const added = sync.add({
      conv, title: 'Комната ' + code, id: m.id, mine, name: m.name,
      sender: m.uid ? m.from + '|' + m.uid : m.from, text: m.text, t: m.t, state: 2,
    }, false);
    if (!added) continue;
    news = true;
    if (Date.now() - m.t > 60000) delete sync.data.unread[conv]; // о старом не напоминаем
  }
  if (!news) return;
  sync.changed();
  clearTimeout(saveRoomChat.timer);
  saveRoomChat.timer = setTimeout(() => sync.run(() => sync.backup()).catch(() => {}), 1500);
}

let roomKey = '', progress = null;
function roomChanged() {
  if (tab !== 'room' || !view) return;
  const key = roomState();
  if (key !== roomKey) drawRoom();
}
const roomState = () => room ? JSON.stringify([room.connected, room.hostOnline, room.playing, room.index,
  room.queue.map(t => t.qid), room.members.map(m => m.id), [...room.talking], voice.recording]) : '';

const clock = ms => Math.floor(ms / 60000) + ':' + String(Math.floor(ms / 1000) % 60).padStart(2, '0');
function cover(track, cls) {
  const box = h('span.cover' + cls, icon('room'));
  // обложки берём по адресу, который прислала комната
  if (/^avatars\.yandex\.net\/[\w./%-]+$/.test(track?.cover || '')) {
    const size = cls === '.big' ? '400x400' : '100x100';
    box.replaceChildren(h('img', { src: 'https://' + track.cover.replace('%%', size), alt: '', referrerPolicy: 'no-referrer' }));
  }
  return box;
}

function drawRoom() {
  roomKey = roomState();
  progress = null;
  if (!room) {
    const code = h('input', { placeholder: 'Код комнаты', maxLength: 12, autocapitalize: 'characters', autocorrect: 'off', ariaLabel: 'Код комнаты' });
    view.replaceChildren(head('Комната'),
      h('form.card.stack', {
        onsubmit: e => {
          e.preventDefault();
          const value = code.value.trim().toUpperCase();
          if (value.length < 6) return toast('Введите код комнаты');
          joinRoom(value, false);
        },
      }, h('h2', 'Есть код от друга?'), code, h('button.primary', { type: 'submit' }, 'Войти в комнату')),
      h('div.card.stack', h('h2', 'Своя комната'),
        h('p.muted', 'Общий чат и разговор голосом. Треки добавляют друзья из приложения на телефоне или ПК.'),
        h('button.quiet', { type: 'button', onclick: () => joinRoom(C.newRoomCode(), true) }, 'Создать комнату')),
      h('p.empty', 'В веб-версии музыка не звучит: здесь видно, что играет, и можно управлять очередью.'));
    return;
  }

  const r = room, track = r.current;
  const status = !r.connected ? 'Подключаюсь…' : !r.hostOnline ? 'Жду создателя комнаты…' : '';
  const chip = h('button.chip', {
    type: 'button',
    onclick: () => {
      const data = { text: 'Код комнаты в приложении «Вместе»: ' + r.code };
      if (navigator.share) navigator.share(data).catch(() => {});
      else navigator.clipboard?.writeText(r.code).then(() => toast('Код скопирован'));
    },
  }, 'Код ' + r.code + '  ↗');

  let player;
  if (track) {
    const slider = h('input.seek', {
      type: 'range', min: 0, max: Math.max(1, track.dur), value: 0, ariaLabel: 'Перемотка',
      oninput: () => { progress.dragging = true; },
      onchange: () => { progress.dragging = false; r.seek(Number(slider.value)); },
    });
    const at = h('span'), total = h('span', clock(track.dur));
    progress = { slider, at };
    player = h('section.player',
      cover(track, '.big'),
      h('h2', track.title), h('p.muted', track.artist + (track.by ? ' · добавил ' + track.by : '')),
      slider, h('div.times', at, total),
      h('div.controls',
        iconButton('prev', 'Предыдущий', () => r.prev()),
        iconButton(r.playing ? 'pause' : 'play', r.playing ? 'Пауза' : 'Играть', () => (r.playing ? r.pause() : r.play()), '.main'),
        iconButton('next', 'Следующий', () => r.next())),
      h('p.muted.note', 'Звук комнаты идёт в приложении на телефоне или ПК'),
      /^\d+$/.test(track.id) ? h('a.quiet.listen', {
        href: 'https://music.yandex.ru/track/' + track.id, target: '_blank', rel: 'noopener noreferrer',
      }, 'Открыть трек в Яндекс Музыке') : null);
  } else {
    player = h('p.empty', 'Очередь пуста. Треки добавляются из приложения на телефоне или ПК.');
  }

  const mic = iconButton('mic', voice.recording ? 'Выключить микрофон' : 'Включить микрофон', () => busy(mic, async () => {
    const v = voice;
    if (v.recording) {
      v.stopRecording();
      r.mic(false);
    } else {
      try {
        await v.startRecording();
      } catch {
        throw new Error('Нет доступа к микрофону: разрешите его в настройках Safari');
      }
      r.mic(true);
    }
    drawRoom();
  }), voice.recording ? '.round.on' : '.round');

  const people = r.members.map(m => h('button.person' + (r.talking.has(m.id) ? '.talking' : ''),
    { type: 'button', onclick: () => showProfile(m) }, avatar(m.uid, m.name), h('small', m.name)));

  const invite = () => {
    if (!sync.data.friends.length) return toast('Друзей пока нет: найдите их во вкладке «Друзья»');
    const close = sheet('Кого пригласить', h('div.list', sync.data.friends.map(f =>
      row(avatar(f.uid, f.name), f.name, '', () => {
        close();
        sync.send(f, 'invite', r.code).then(() => toast('Приглашение отправлено'), e => toast(e.message));
      }))));
  };

  const queue = r.queue.map((t, i) => h('div.row' + (i === r.index ? '.current' : ''),
    h('button.pick', { type: 'button', onclick: () => r.jump(t.qid) }, cover(t, ''),
      h('span.grow', h('b', t.title), h('small', t.artist)), h('span.meta', clock(t.dur))),
    iconButton('close', 'Убрать из очереди', () => r.remove(t.qid))));

  view.replaceChildren(
    h('header', h('h1', 'Комната'), chip),
    status ? h('p.status', status) : '',
    player,
    h('div.actions', mic,
      h('button.quiet', { type: 'button', onclick: () => openChat('r:' + r.code, 'Комната ' + r.code) }, 'Чат'),
      h('button.quiet', { type: 'button', onclick: invite }, 'Пригласить')),
    h('section', h('h2', 'Кто здесь'), h('div.people', people)),
    queue.length ? h('section', h('h2', 'Очередь'), h('div.list', queue)) : '',
    h('button.quiet.danger', { type: 'button', onclick: async () => { await leaveRoom(); draw(); } }, 'Выйти из комнаты'));
  tick();
}

function tick() {
  if (!room || !progress || !progress.at.isConnected) return;
  const pos = Math.min(room.position(), room.current?.dur || 0);
  if (!progress.dragging) progress.slider.value = pos;
  progress.slider.style.setProperty('--done', (100 * progress.slider.value / progress.slider.max) + '%');
  progress.at.textContent = clock(progress.slider.value);
}
setInterval(tick, 500);

// ---- запуск ----

function started() {
  mainScreen();
  sync.start().catch(() => {});
}

document.addEventListener('visibilitychange', () => {
  if (document.visibilityState !== 'visible' || !sync.session) return;
  // iOS замораживает страницу в фоне: переподключаемся
  sync.start().catch(() => {});
  room?.mqtt.revive();
  voice?.mqtt.revive();
});

// высота с учётом клавиатуры
const viewport = () => {
  const v = window.visualViewport;
  document.documentElement.style.setProperty('--height', (v ? v.height : innerHeight) + 'px');
  document.documentElement.style.setProperty('--top', (v ? v.offsetTop : 0) + 'px');
};
window.visualViewport?.addEventListener('resize', viewport);
window.visualViewport?.addEventListener('scroll', viewport);
viewport();

if (!globalThis.CompressionStream || !crypto.randomUUID) {
  root.replaceChildren(h('main.auth', h('h1', 'Вместе'), h('p', 'Нужна более новая версия Safari: iOS 16.4 или выше.')));
} else if (sync.session) {
  started();
} else {
  authScreen();
}
