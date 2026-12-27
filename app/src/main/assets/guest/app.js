(() => {
  'use strict';

  const $ = id => document.getElementById(id);
  const workspace = $('workspace');
  const draft = $('draft');
  const messages = $('messages');
  const drafts = new Map();
  const outbox = new Map();
  const seen = new Map();
  let state = null;
  let cursor = '';
  let roomId = '';
  let peerId = '';
  let timer;
  let polling = false;
  let failures = 0;
  let ready = false;
  let joining = false;
  let openHostInRoom = '';
  let notice = '';
  let chatNotice = '';
  let messageSignature = '';

  const room = () => state?.rooms.find(item => item.id === roomId);
  const key = (roomKey = roomId, peerKey = peerId) => `${roomKey}:${peerKey}`;
  const text = (id, value) => { $(id).textContent = value || ''; };

  async function request(path, body) {
    const control = new AbortController();
    const timeout = setTimeout(() => control.abort(), 6000);
    try {
      const options = { signal: control.signal, cache: 'no-store' };
      if (body) Object.assign(options, {
        method: 'POST', headers: { 'Content-Type': 'application/json', 'X-Samipya': '1' }, body: JSON.stringify(body),
      });
      const response = await fetch(path, options);
      const payload = await response.json();
      if (!response.ok) throw Object.assign(new Error(payload.message || 'Request failed.'), { status: response.status });
      return payload;
    } finally {
      clearTimeout(timeout);
    }
  }

  function schedule(delay = 1800) {
    clearTimeout(timer);
    if (ready) timer = setTimeout(poll, delay);
  }

  async function start() {
    if (joining) return;
    joining = true;
    $('retry').hidden = true;
    const invite = new URLSearchParams(location.hash.slice(1)).get('invite');
    try {
      if (invite) {
        const joined = await request('/api/join', { inviteToken: invite });
        roomId = joined.roomId;
        openHostInRoom = roomId;
        history.replaceState(null, '', location.pathname);
      }
      ready = true;
      cursor = '';
      await poll();
    } catch (error) {
      showWelcome(error.status ? error.message : 'Check that you joined the host’s Wi-Fi, then try again.', true);
    } finally {
      joining = false;
    }
  }

  async function poll() {
    if (polling || !ready) return;
    polling = true;
    clearTimeout(timer);
    try {
      const result = await request(cursor ? `/api/updates?after=${encodeURIComponent(cursor)}` : '/api/state');
      failures = 0;
      text('status', 'Connected');
      if (result.state) applyState(result.state);
      cursor = result.cursor;
      for (const entry of outbox.values()) if (entry.status === 'waiting' && roomExists(entry.roomId)) send(entry);
    } catch (error) {
      if (error.status === 401) {
        ready = false;
        showWelcome('Scan a current room QR to join chat.', false);
      } else {
        failures++;
        text('status', 'Reconnecting…');
        if (!state) showWelcome('Check that you are connected to the host’s Wi-Fi.', true);
      }
    } finally {
      polling = false;
      schedule(failures ? Math.min(12_000, 1800 * 2 ** failures) : document.hidden ? 6000 : 1800);
    }
  }

  function roomExists(id) { return state?.rooms.some(item => item.id === id); }

  function applyState(next) {
    state = next;
    const current = room();
    if (!current) {
      const missing = roomId;
      selectPeer('');
      roomId = state.rooms[0]?.id || '';
      if (state.closed.includes(missing)) notice = 'Your previous room ended.';
      else if (state.removed.includes(missing)) notice = 'The host removed you from your previous room.';
    } else if (peerId && !current.people.some(person => person.id === peerId)) {
      selectPeer('');
      notice = 'That person is no longer in this room.';
    }
    for (const [id, entry] of outbox) {
      const thread = state.rooms.find(item => item.id === entry.roomId)?.threads.find(item => item.peerId === entry.peerId);
      if (thread?.messages.some(message => message.clientId === id && message.senderId === state.guestId)) outbox.delete(id);
      else if (!roomExists(entry.roomId) && entry.status !== 'sent') entry.status = 'failed';
    }
    if (!room()) {
      showWelcome(notice || 'Scan a room QR to join chat.', false);
      return;
    }
    if (openHostInRoom === roomId) {
      const host = room().people.find(person => person.isHost);
      if (host) selectPeer(host.id);
      openHostInRoom = '';
    }
    $('welcome').hidden = true;
    workspace.hidden = false;
    render();
  }

  function showWelcome(message, retry) {
    const content = [...drafts.values(), ...Array.from(outbox.values()).filter(item => item.status !== 'sent').map(item => item.text)].filter(Boolean);
    workspace.hidden = true;
    $('welcome').hidden = false;
    $('retry').hidden = !retry;
    $('recovery').hidden = !content.length;
    $('recovery-text').value = content.join('\n\n');
    text('welcome-text', message);
    if (!ready) text('status', 'No active room');
  }

  function selectPeer(value) {
    if (peerId) drafts.set(key(), draft.value);
    peerId = value;
    draft.value = drafts.get(key()) || '';
    chatNotice = '';
    workspace.classList.toggle('chat-open', Boolean(value));
  }

  function element(tag, label, className) {
    const node = document.createElement(tag);
    if (label) node.textContent = label;
    if (className) node.className = className;
    return node;
  }

  function render() {
    const current = room();
    if (!current) return;
    const picker = $('rooms');
    const options = state.rooms.map(item => {
      const option = element('option', item.title);
      option.value = item.id;
      return option;
    });
    const prior = Array.from(picker.options, item => `${item.value}:${item.text}`).join('|');
    if (prior !== options.map(item => `${item.value}:${item.text}`).join('|')) picker.replaceChildren(...options);
    picker.value = roomId;
    const me = current.people.find(person => person.id === state.guestId);
    text('identity', me ? `You are ${me.name} · ${me.badge}` : '');
    text('notice', notice);
    $('notice').hidden = !notice;
    $('meetup').hidden = !current.card;
    text('meetup-place', current.card?.place);
    text('meetup-time', current.card?.time);
    text('meetup-note', current.card?.note);
    const active = current.people.find(person => person.id === peerId);
    const thread = current.threads.find(item => item.peerId === peerId);
    if (thread?.messages.length && !document.hidden) markSeen(peerId, thread.messages.at(-1).order);
    renderPeople(current);
    text('peer', active?.name || 'Messages');
    text('presence', active ? [active.badge, active.online ? 'Online' : 'Away'].filter(Boolean).join(' · ') : '');
    $('composer').hidden = !active || current.blocked.includes(peerId);
    $('block').hidden = !active;
    text('block', current.blocked.includes(peerId) ? 'Unblock' : 'Block');
    text('chat-status', chatNotice);
    $('chat-status').hidden = !chatNotice;
    renderMessages(thread?.messages || [], active);
  }

  function seenKey(peer) { return `samipya-seen:${state.guestId}:${key(roomId, peer)}`; }
  function readSeen(peer) {
    const id = seenKey(peer);
    if (!seen.has(id)) {
      let saved = 0;
      try { saved = Number(localStorage.getItem(id)) || 0; } catch (_) { /* Session-only while storage is unavailable. */ }
      seen.set(id, saved);
    }
    return seen.get(id);
  }

  function markSeen(peer, order) {
    if (order <= readSeen(peer)) return;
    const id = seenKey(peer);
    seen.set(id, order);
    try { localStorage.setItem(id, String(order)); } catch (_) { /* Session-only while storage is unavailable. */ }
  }

  function renderPeople(current) {
    const others = current.people.filter(person => person.id !== state.guestId);
    const list = $('people');
    const focused = document.activeElement?.dataset.person;
    const focusedList = document.activeElement?.closest('ul')?.id;
    const threads = new Map(current.threads.map(thread => [thread.peerId, thread.messages]));
    const itemFor = person => {
      const item = element('li');
      const button = element('button', '', 'person');
      button.type = 'button';
      button.dataset.person = person.id;
      button.setAttribute('aria-current', String(person.id === peerId));
      const label = element('span', person.name);
      label.append(element('small', [person.badge, person.online ? 'Online' : 'Away'].filter(Boolean).join(' · ')));
      button.append(label);
      const unread = threads.get(person.id)?.filter(message => message.order > readSeen(person.id) && message.senderId !== state.guestId).length;
      if (unread) {
        const badge = element('span', String(unread), 'unread');
        badge.setAttribute('aria-label', `${unread} unread`);
        button.append(badge);
      }
      button.addEventListener('click', () => { selectPeer(person.id); render(); });
      item.append(button);
      return item;
    };
    const chats = others.filter(person => threads.has(person.id)).sort((a, b) => threads.get(b.id).at(-1).order - threads.get(a.id).at(-1).order);
    $('chat-list').hidden = !chats.length;
    $('chats').replaceChildren(...chats.map(itemFor));
    list.replaceChildren(...(others.length ? others.map(itemFor) : [element('li', 'Share this room’s QR to invite someone.')]));
    if (focused && focusedList) Array.from($(focusedList).querySelectorAll('button')).find(button => button.dataset.person === focused)?.focus();
  }

  function renderMessages(items, active) {
    const pending = Array.from(outbox.values()).filter(entry => entry.roomId === roomId && entry.peerId === peerId);
    const signature = JSON.stringify([key(), Boolean(active), items.map(item => item.id), pending.map(item => [item.id, item.status])]);
    if (signature === messageSignature) return;
    const stick = !messageSignature || !messageSignature.startsWith(`[${JSON.stringify(key())},`) ||
      messages.scrollHeight - messages.scrollTop - messages.clientHeight < 70;
    messageSignature = signature;
    const bubbles = items.map(item => {
      const mine = item.senderId === state.guestId;
      const row = element('article', '', `bubble${mine ? ' mine' : ''}`);
      row.append(element('p', item.text), element('small', mine ? 'Sent' : new Date(item.at).toLocaleTimeString([], { hour: 'numeric', minute: '2-digit' })));
      return row;
    });
    for (const entry of pending) {
      const row = element('article', '', 'bubble mine');
      const labels = { sending: 'Sending…', waiting: 'Waiting for connection', sent: 'Sent', failed: 'Couldn’t send' };
      row.append(element('p', entry.text), element('small', labels[entry.status]));
      if (entry.error) row.append(element('small', entry.error));
      if (entry.status === 'failed') {
        const edit = element('button', 'Edit');
        edit.type = 'button';
        edit.addEventListener('click', () => {
          if (draft.value) return;
          draft.value = entry.text;
          drafts.set(key(), draft.value);
          outbox.delete(entry.id);
          render();
          draft.focus();
        });
        row.append(edit);
      }
      bubbles.push(row);
    }
    messages.replaceChildren(...(bubbles.length ? bubbles : [element('p', active ? 'Send the first message.' : 'Choose someone to start a conversation.', 'empty')]));
    if (stick) messages.scrollTop = messages.scrollHeight;
  }

  function messageId() {
    return Array.from(crypto.getRandomValues(new Uint8Array(16)), value => value.toString(16).padStart(2, '0')).join('');
  }

  async function send(entry) {
    entry.status = 'sending';
    entry.error = '';
    render();
    try {
      await request(`/api/rooms/${entry.roomId}/messages`, { recipientId: entry.peerId, text: entry.text, clientMessageId: entry.id });
      entry.status = 'sent';
      schedule(0);
    } catch (error) {
      entry.status = !error.status || error.status === 429 || error.status >= 500 ? 'waiting' : 'failed';
      entry.error = entry.status === 'failed' ? error.message : '';
    }
    render();
  }

  $('rooms').addEventListener('change', event => {
    selectPeer('');
    roomId = event.target.value;
    notice = '';
    render();
  });
  $('back').addEventListener('click', () => { selectPeer(''); render(); });
  $('retry').addEventListener('click', start);
  draft.addEventListener('input', () => { if (peerId) drafts.set(key(), draft.value); });
  $('composer').addEventListener('submit', event => {
    event.preventDefault();
    if (!room() || !peerId || !draft.value.trim()) return;
    if (outbox.size >= 25) { chatNotice = 'Wait for pending messages before sending more.'; render(); return; }
    const id = messageId();
    const entry = { id, roomId, peerId, text: draft.value.trim(), status: 'waiting' };
    outbox.set(id, entry);
    draft.value = '';
    drafts.delete(key());
    chatNotice = '';
    send(entry);
  });
  $('block').addEventListener('click', async () => {
    const current = room();
    if (!current || !peerId) return;
    try {
      await request(`/api/rooms/${roomId}/block`, { guestId: peerId, blocked: !current.blocked.includes(peerId) });
      schedule(0);
    } catch (error) { chatNotice = error.message; render(); }
  });
  document.addEventListener('visibilitychange', () => { if (!document.hidden) schedule(0); });
  window.addEventListener('online', () => schedule(0));
  start();
})();
