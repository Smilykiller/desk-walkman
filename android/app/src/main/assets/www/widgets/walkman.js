import { W } from '../registry.js';
import { holdDrag } from './basic.js';
import { averageColor, bridge, emit, fmtTime, h, haptic, setArtColor, walkmanState, setWalkmanState } from '../main.js';

const OUTPUT_ICONS = {
  BLUETOOTH: '<svg viewBox="0 0 24 24" aria-hidden="true"><path d="m17.71 7.71-5.71-5.71h-1v7.59l-4.59-4.59-1.41 1.41 5.59 5.59-5.59 5.59 1.41 1.41 4.59-4.59v7.59h1l5.71-5.71-4.3-4.29zm-4.71-1.88 1.88 1.88-1.88 1.88zm1.88 10.46-1.88 1.88v-3.76z"/></svg>',
  WIRED: '<svg viewBox="0 0 24 24" aria-hidden="true"><path d="M12 3a9 9 0 0 0-9 9v7a2 2 0 0 0 2 2h3v-8H5v-1a7 7 0 0 1 14 0v1h-3v8h3a2 2 0 0 0 2-2v-7a9 9 0 0 0-9-9z"/></svg>',
  USB_DAC: '<svg viewBox="0 0 24 24" aria-hidden="true"><path d="M15 7v4h1v2h-3V5h2l-3-4-3 4h2v8H8v-2.07c.7-.37 1.2-1.08 1.2-1.93a2.2 2.2 0 0 0-4.4 0c0 .85.5 1.56 1.2 1.93V13a2 2 0 0 0 2 2h3v3.05c-.71.37-1.2 1.1-1.2 1.95a2.2 2.2 0 0 0 4.4 0c0-.85-.49-1.58-1.2-1.95V15h3a2 2 0 0 0 2-2v-2h1V7z"/></svg>',
  SPEAKER: '<svg viewBox="0 0 24 24" aria-hidden="true"><path d="M3 9v6h4l5 5V4L7 9H3zm13.5 3A4.5 4.5 0 0 0 14 7.97v8.05c1.48-.73 2.5-2.25 2.5-4.02zM14 3.23v2.06c2.89.86 5 3.54 5 6.71s-2.11 5.85-5 6.71v2.06c4.01-.91 7-4.49 7-8.77s-2.99-7.86-7-8.77z"/></svg>',
};

const REPEAT_LABELS = ['Repeat: Off', 'Repeat: One', 'Repeat: All'];
const SPEEDS = [0.75, 1.0, 1.25, 1.5, 1.75, 2.0];
const SORT_LABELS = {
  'TITLE_AZ:true': 'A–Z ↑',
  'TITLE_AZ:false': 'Z–A ↓',
  'MOST_PLAYED:false': 'Most Played ↓',
  'MOST_PLAYED:true': 'Least Played ↑',
  'NEWLY_ADDED:false': 'Newly Added ↓',
  'NEWLY_ADDED:true': 'Oldest Added ↑',
};
const SHUFFLE_HOLD_MS = 420;

function livePosMs(st) {
  if (!st) return 0;
  let p = Number(st.positionMs) || 0;
  if (st.isPlaying && st.sampleAt > 0 && st.receivedAt > 0) {
    const dt = Math.max(0, performance.now() - st.receivedAt);
    p += dt * (Number(st.speed) || 1);
  }
  const dur = Number(st.durationMs) || 0;
  return dur > 0 ? Math.min(dur, Math.max(0, p)) : Math.max(0, p);
}

W.walkman = {
  needs: ['walkman', 'fast'],
  bare: false,
  create(box) {
    box.classList.add('w-walkman');
    box.innerHTML = `
      <div class="wk-grid">
        <div class="wk-left">
          <div class="wk-head">
            <div class="wk-brand">
              <span class="wk-badge">WALKMAN</span>
              <span class="wk-fmt">OFFLINE</span>
            </div>
            <div class="wk-head-actions">
              <button type="button" class="wk-pill wk-out-btn" aria-label="Audio output">
                <span class="wk-out-ico"></span>
                <span class="wk-out-label">Output</span>
              </button>
              <div class="wk-menu-wrap">
                <button type="button" class="wk-icon-btn wk-more-btn" aria-label="More options" aria-expanded="false">
                  <svg viewBox="0 0 24 24" aria-hidden="true"><circle cx="12" cy="5" r="2"/><circle cx="12" cy="12" r="2"/><circle cx="12" cy="19" r="2"/></svg>
                </button>
                <div class="wk-dropdown" hidden>
                  <button type="button" class="wk-dd-item" data-dd="playlists">
                    <svg viewBox="0 0 24 24"><path d="M15 6H3v2h12V6zm0 4H3v2h12v-2zM3 16h8v-2H3v2zM17 6v8.18c-.31-.11-.65-.18-1-.18-1.66 0-3 1.34-3 3s1.34 3 3 3 3-1.34 3-3V8h3V6h-5z"/></svg>
                    <span>Playlists</span>
                  </button>
                  <button type="button" class="wk-dd-item" data-dd="app">
                    <svg viewBox="0 0 24 24"><path d="M19 19H5V5h7V3H5a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h14c1.1 0 2-.9 2-2v-7h-2v7zM14 3v2h3.59l-9.83 9.83 1.41 1.41L19 6.41V10h2V3h-7z"/></svg>
                    <span>App (Full Walkman)</span>
                  </button>
                  <div class="wk-dd-sep"></div>
                  <button type="button" class="wk-dd-item" data-dd="sort">
                    <svg viewBox="0 0 24 24"><path d="M3 18h6v-2H3v2zM3 6v2h18V6H3zm0 7h12v-2H3v2z"/></svg>
                    <span class="wk-dd-sort">Sort: A–Z ↑</span>
                    <svg class="wk-dd-arrow" viewBox="0 0 24 24" aria-hidden="true"><path d="M8.59 16.59 13.17 12 8.59 7.41 10 6l6 6-6 6z"/></svg>
                  </button>
                  <button type="button" class="wk-dd-item" data-dd="repeat">
                    <svg viewBox="0 0 24 24"><path d="M7 7h10v3l4-4-4-4v3H5v6h2V7zm10 10H7v-3l-4 4 4 4v-3h12v-6h-2v4z"/></svg>
                    <span class="wk-dd-repeat">Repeat: Off</span>
                  </button>
                  <button type="button" class="wk-dd-item" data-dd="speed">
                    <svg viewBox="0 0 24 24"><path d="M20.38 8.57l-1.23 1.85a8 8 0 0 1-.22 7.58H5.07A8 8 0 0 1 15.58 6.85l1.85-1.23A10 10 0 0 0 3.35 19a2 2 0 0 0 1.72 1h13.85a2 2 0 0 0 1.74-1 10 10 0 0 0-.27-10.44zm-9.79 6.84a2 2 0 0 0 2.83 0l5.66-8.49-8.49 5.66a2 2 0 0 0 0 2.83z"/></svg>
                    <span class="wk-dd-speed">Speed: 1.0x</span>
                  </button>
                  <button type="button" class="wk-dd-item" data-dd="scan">
                    <svg viewBox="0 0 24 24"><path d="M17.65 6.35A7.958 7.958 0 0 0 12 4c-4.42 0-7.99 3.58-7.99 8s3.57 8 7.99 8c3.73 0 6.84-2.55 7.73-6h-2.08A5.99 5.99 0 0 1 12 18c-3.31 0-6-2.69-6-6s2.69-6 6-6c1.66 0 3.14.69 4.22 1.78L13 11h7V4l-2.35 2.35z"/></svg>
                    <span>Scan Full Storage</span>
                  </button>
                  <button type="button" class="wk-dd-item wk-dd-allfiles" data-dd="allfiles" hidden>
                    <svg viewBox="0 0 24 24"><path d="M10 4H4c-1.1 0-1.99.9-1.99 2L2 18c0 1.1.9 2 2 2h16c1.1 0 2-.9 2-2V8c0-1.1-.9-2-2-2h-8l-2-2z"/></svg>
                    <span>Allow Full Storage</span>
                  </button>
                </div>
              </div>
            </div>
          </div>

          <div class="m-top wk-hero">
            <div class="art-wrap wk-art-btn" role="button" tabindex="0" aria-label="Play or Pause">
              <img class="art" alt="">
              <div class="art-ph">♪</div>
            </div>
            <div class="m-text wk-text">
              <div class="m-title wk-title">Walkman Ready</div>
              <div class="m-artist wk-artist">Tap Play or pick a playlist</div>
              <div class="wk-album"></div>
            </div>
            <div class="wk-hero-actions">
              <button type="button" class="wk-icon-btn wk-fav-btn" aria-label="Favorite" title="Favorite">
                <svg class="wk-heart-off" viewBox="0 0 24 24"><path d="M16.5 3c-1.74 0-3.41.81-4.5 2.09C10.91 3.81 9.24 3 7.5 3 4.42 3 2 5.42 2 8.5c0 3.78 3.4 6.86 8.55 11.54L12 21.35l1.45-1.32C18.6 15.36 22 12.28 22 8.5 22 5.42 19.58 3 16.5 3zm-4.4 15.55-.1.1-.1-.1C7.14 14.24 4 11.39 4 8.5 4 6.5 5.5 5 7.5 5c1.54 0 3.04.99 3.57 2.36h1.87C13.46 5.99 14.96 5 16.5 5c2 0 3.5 1.5 3.5 3.5 0 2.89-3.14 5.74-7.9 10.05z"/></svg>
                <svg class="wk-heart-on" viewBox="0 0 24 24"><path d="m12 21.35-1.45-1.32C5.4 15.36 2 12.28 2 8.5 2 5.42 4.42 3 7.5 3c1.74 0 3.41.81 4.5 2.09C13.09 3.81 14.76 3 16.5 3 19.58 3 22 5.42 22 8.5c0 3.78-3.4 6.86-8.55 11.54L12 21.35z"/></svg>
              </button>
              <button type="button" class="wk-icon-btn wk-addpl-btn" aria-label="Add to Playlist" title="Add to Playlist">
                <svg viewBox="0 0 24 24"><path d="M14 10H2v2h12v-2zm0-4H2v2h12V6zm4 8v-4h-2v4h-4v2h4v4h2v-4h4v-2h-4zM2 16h8v-2H2v2z"/></svg>
              </button>
            </div>
          </div>

          <div class="m-progress wk-progress">
            <div class="bar" role="slider" tabindex="0" aria-label="Position" aria-valuemin="0">
              <div class="fill"></div>
              <div class="scrub-tip" aria-hidden="true">0:00</div>
            </div>
            <div class="times"><span class="m-pos">0:00</span><span class="m-dur">0:00</span></div>
          </div>

          <div class="wk-controls-row">
            <div class="m-controls wk-transport">
              <button type="button" class="ic sm wk-shuf-btn" aria-label="Shuffle" title="Shuffle">
                <svg viewBox="0 0 24 24"><path d="M10.59 9.17 5.41 4 4 5.41l5.17 5.17 1.42-1.41zM14.5 4l2.04 2.04L4 18.59 5.41 20 17.96 7.46 20 9.5V4h-5.5zm.33 9.41-1.41 1.41 3.13 3.13L14.5 20H20v-5.5l-2.04 2.04-3.13-3.13z"/></svg>
              </button>
              <button type="button" class="ic" data-wk="prev" aria-label="Previous">
                <svg viewBox="0 0 24 24"><path d="M6 5h2v14H6zM20 5v14L9.5 12z"/></svg>
              </button>
              <button type="button" class="ic play wk-play-btn" data-wk="playpause" aria-label="Play or Pause">
                <svg class="i-play" viewBox="0 0 24 24"><path d="M8 5v14l11-7z"/></svg>
                <svg class="i-pause" viewBox="0 0 24 24"><path d="M7 5h4v14H7zM13 5h4v14h-4z"/></svg>
              </button>
              <button type="button" class="ic" data-wk="next" aria-label="Next">
                <svg viewBox="0 0 24 24"><path d="M16 5h2v14h-2zM4 5v14l10.5-7z"/></svg>
              </button>
              <button type="button" class="ic sm wk-eq-btn" aria-label="Equalizer" title="Equalizer">
                <svg viewBox="0 0 24 24"><path d="M10 20h4V4h-4v16zm-6 0h4v-8H4v8zM16 9v11h4V9h-4z"/></svg>
              </button>
              <button type="button" class="wk-pill wk-sleep-btn" aria-label="Sleep Timer" title="Sleep Timer">
                <svg viewBox="0 0 24 24" aria-hidden="true"><path d="M12.34 2.02C6.59 1.82 2 6.42 2 12c0 5.52 4.48 10 10 10 3.71 0 6.93-2.02 8.66-5.02-7.51-.25-12.09-8.43-8.32-14.96z"/></svg>
                <span class="wk-sleep-lbl">Sleep</span>
              </button>
            </div>
            <div class="vol wk-vol">
              <button type="button" class="ic sm mute wk-mute-btn" aria-label="Mute">
                <svg class="i-vol" viewBox="0 0 24 24"><path d="M4 9v6h4l5 4V5L8 9zm11.5 3a4.5 4.5 0 0 0-2.5-4v8a4.5 4.5 0 0 0 2.5-4z"/></svg>
                <svg class="i-mute" viewBox="0 0 24 24"><path d="M4 9v6h4l5 4V5L8 9zm12.6 3 2.2-2.2-1.4-1.4-2.2 2.2-2.2-2.2-1.4 1.4 2.2 2.2-2.2 2.2 1.4 1.4 2.2-2.2 2.2 2.2 1.4-1.4z"/></svg>
              </button>
              <span class="vol-slide"><input type="range" class="volr wk-volr" min="0" max="100" step="1" value="50"><span class="vol-guard wk-vol-guard" aria-hidden="true"></span></span>
              <span class="vol-val wk-vol-val">--</span>
            </div>
          </div>
        </div>

        <div class="wk-right">
          <div class="wk-q-head">
            <span class="wk-q-title">QUEUE</span>
            <span class="wk-q-count">0 tracks</span>
            <button type="button" class="wk-q-action" hidden>Grant Access</button>
          </div>
          <div class="wk-q-list"></div>
        </div>
      </div>

      <div class="wk-modal-backdrop" hidden>
        <div class="wk-modal" role="dialog" aria-modal="true">
          <div class="wk-modal-head">
            <b class="wk-modal-title"></b>
            <button type="button" class="wk-modal-close" aria-label="Close">✕</button>
          </div>
          <div class="wk-modal-body"></div>
        </div>
      </div>
    `;

    const q = (s) => box.querySelector(s);
    const img = q('.art');
    const bar = q('.bar');
    const tip = q('.scrub-tip');
    const fill = q('.fill');
    const posEl = q('.m-pos');
    const durEl = q('.m-dur');
    const titleEl = q('.wk-title');
    const artistEl = q('.wk-artist');
    const albumEl = q('.wk-album');
    const fmtEl = q('.wk-fmt');
    const favBtn = q('.wk-fav-btn');
    const addPlBtn = q('.wk-addpl-btn');
    const shufBtn = q('.wk-shuf-btn');
    const eqBtn = q('.wk-eq-btn');
    const sleepBtn = q('.wk-sleep-btn');
    const sleepLbl = q('.wk-sleep-lbl');
    const outBtn = q('.wk-out-btn');
    const outIco = q('.wk-out-ico');
    const outLbl = q('.wk-out-label');
    const moreBtn = q('.wk-more-btn');
    const dropdown = q('.wk-dropdown');
    const ddSort = q('.wk-dd-sort');
    const ddRepeat = q('.wk-dd-repeat');
    const ddSpeed = q('.wk-dd-speed');
    const ddAllFiles = q('.wk-dd-allfiles');
    const qList = q('.wk-q-list');
    const qCount = q('.wk-q-count');
    const qAction = q('.wk-q-action');
    const volRange = q('.wk-volr');
    const volVal = q('.wk-vol-val');
    const modalBackdrop = q('.wk-modal-backdrop');
    const modalTitle = q('.wk-modal-title');
    const modalBody = q('.wk-modal-body');

    let loadedArtKey = '';
    let activeQueueVer = -1;
    let activeQueueCurIdx = -1;
    let cachedQueue = [];
    let modalKind = '';
    let activeSortScope = 'all';
    let scrub = null;
    let volTimer = 0;
    let audioHoldUntil = 0;
    let lastAudioSyncAt = 0;
    let playHoldUntil = 0;
    let playHoldWant = false;
    let lastPosSec = -1;
    let lastDurSec = -1;
    let lastPct = -1;
    let lastPosKnown = false;
    let lastOutKey = '';
    let qWinStart = -1;
    let qWinEnd = -1;
    let qScrollRaf = 0;
    const ROW_STEP = 50;
    const BUFFER_ROWS = 6;
    const isAndroidAssets = location.hostname === 'appassets.androidplatform.net';

    img.addEventListener('load', () => {
      img.classList.add('on');
      try { setArtColor(averageColor(img)); } catch (_) {}
    });
    img.addEventListener('error', () => img.classList.remove('on'));

    const closeDropdown = () => {
      dropdown.hidden = true;
      moreBtn.setAttribute('aria-expanded', 'false');
    };

    const closeModal = () => {
      modalKind = '';
      modalBackdrop.hidden = true;
      modalBody.replaceChildren();
    };

    q('.wk-modal-close').addEventListener('click', closeModal);
    modalBackdrop.addEventListener('click', (e) => {
      if (e.target === modalBackdrop) closeModal();
    });

    const onDocClick = (e) => {
      if (!dropdown.hidden && !e.target.closest('.wk-menu-wrap')) closeDropdown();
    };
    document.addEventListener('click', onDocClick);

    const refreshFromNative = () => {
      if (!bridge?.walkmanState) return null;
      try {
        const raw = bridge.walkmanState();
        if (raw && raw !== 'null') return setWalkmanState(raw);
      } catch (_) {}
      return walkmanState;
    };

    const sendAction = (name, arg = '') => {
      haptic();
      if (name === 'playpause' && walkmanState) {
        const curReady = !!(walkmanState.playWhenReady ?? walkmanState.isPlaying);
        const next = !curReady;
        playHoldWant = next;
        playHoldUntil = performance.now() + 320;
        walkmanState.playWhenReady = next;
        walkmanState.isPlaying = next;
        walkmanState.receivedAt = performance.now();
        box.classList.toggle('playing', next);
        const curNum = qList.querySelector('.wk-q-item.current .wk-q-num');
        if (curNum) curNum.textContent = next ? '▸' : '⏸';
        const curRow = qList.querySelector('.wk-q-item.current');
        if (curRow) curRow.classList.toggle('active', next);
        bridge?.walkmanAction?.('playpause', '');
        return;
      }
      bridge?.walkmanAction?.(name, String(arg));
    };

    // Artwork tap toggles Play / Pause
    q('.wk-art-btn').addEventListener('click', () => sendAction('playpause'));
    q('.wk-art-btn').addEventListener('keydown', (e) => {
      if (e.key === 'Enter' || e.key === ' ') { e.preventDefault(); sendAction('playpause'); }
    });

    box.querySelectorAll('[data-wk]').forEach((btn) => {
      btn.addEventListener('click', () => sendAction(btn.dataset.wk));
    });
    favBtn.addEventListener('click', () => {
      const uri = walkmanState?.current?.uri || '';
      sendAction('favorite', uri);
    });
    addPlBtn.addEventListener('click', () => {
      haptic();
      openAddToPlaylistModal();
    });

    // Shuffle tap (reorders queue) + Long-press popup (Random + Smart Tempo Moods)
    let shufTimer = 0;
    let shufHeld = false;
    let shufOwner = null;
    let shufX0 = 0;
    let shufY0 = 0;
    const cancelShufHold = () => { clearTimeout(shufTimer); shufTimer = 0; };
    shufBtn.addEventListener('pointerdown', (e) => {
      if (shufOwner !== null || (e.pointerType === 'mouse' && e.button !== 0)) return;
      shufOwner = e.pointerId;
      shufHeld = false;
      shufX0 = e.clientX;
      shufY0 = e.clientY;
      cancelShufHold();
      shufTimer = setTimeout(() => {
        shufTimer = 0;
        shufHeld = true;
        haptic();
        openShuffleModal();
      }, SHUFFLE_HOLD_MS);
    });
    shufBtn.addEventListener('pointermove', (e) => {
      if (shufTimer && e.pointerId === shufOwner && Math.hypot(e.clientX - shufX0, e.clientY - shufY0) > 10) {
        cancelShufHold();
      }
    });
    for (const ev of ['pointerup', 'pointercancel', 'pointerleave']) {
      shufBtn.addEventListener(ev, (e) => {
        if (e.pointerId === shufOwner) {
          cancelShufHold();
          shufOwner = null;
        }
      });
    }
    shufBtn.addEventListener('contextmenu', (e) => e.preventDefault());
    shufBtn.addEventListener('click', () => {
      if (shufHeld) { shufHeld = false; return; }
      sendAction('shuffle');
    });

    // 3-dot dropdown
    moreBtn.addEventListener('click', (e) => {
      e.stopPropagation();
      haptic();
      const open = dropdown.hidden;
      dropdown.hidden = !open;
      moreBtn.setAttribute('aria-expanded', String(open));
    });

    dropdown.querySelectorAll('[data-dd]').forEach((item) => {
      item.addEventListener('click', () => {
        const action = item.dataset.dd;
        closeDropdown();
        haptic();
        if (action === 'playlists') {
          openPlaylistsModal();
        } else if (action === 'sort') {
          openSortModal();
        } else if (action === 'app') {
          bridge?.walkmanOpenApp?.();
        } else if (action === 'repeat') {
          sendAction('repeat');
        } else if (action === 'speed') {
          const cur = Number(walkmanState?.speed) || 1.0;
          const idx = SPEEDS.findIndex((s) => Math.abs(s - cur) < 0.05);
          const next = SPEEDS[(idx + 1) % SPEEDS.length];
          sendAction('speed', next);
        } else if (action === 'scan') {
          sendAction('scan');
        } else if (action === 'allfiles') {
          bridge?.walkmanRequestAllFiles?.();
        }
      });
    });

    // Audio Output Device Modal
    const openOutputsModal = () => {
      modalKind = 'outputs';
      modalTitle.textContent = 'Audio Output Device';
      renderOutputsModal();
      modalBackdrop.hidden = false;
    };

    const renderOutputsModal = () => {
      const list = walkmanState?.outputs || [];
      if (!list.length) {
        modalBody.replaceChildren(h('div', 'wk-modal-empty', 'Only default system output is currently available.'));
        return;
      }
      const frag = document.createDocumentFragment();
      for (const opt of list) {
        const row = h('button', 'wk-opt-row' + (opt.active ? ' active' : ''));
        row.type = 'button';
        const ico = h('span', 'wk-opt-ico');
        ico.innerHTML = OUTPUT_ICONS[opt.kind] || OUTPUT_ICONS.SPEAKER;
        const meta = h('span', 'wk-opt-meta',
          h('b', '', opt.label),
          h('small', '', opt.subtitle || '')
        );
        const tag = h('span', 'wk-opt-tag', opt.active ? 'ACTIVE' : 'SELECT');
        row.append(ico, meta, tag);
        row.addEventListener('click', () => {
          haptic();
          bridge?.walkmanSelectOutput?.(opt.id);
          setTimeout(() => { refreshFromNative(); emit('walkman'); closeModal(); }, 80);
        });
        frag.appendChild(row);
      }
      modalBody.replaceChildren(frag);
    };

    outBtn.addEventListener('click', () => { haptic(); openOutputsModal(); });

    // Sleep Timer Modal
    const openSleepModal = () => {
      modalKind = 'sleep';
      modalTitle.textContent = 'Sleep Timer';
      renderSleepModal();
      modalBackdrop.hidden = false;
    };

    const renderSleepModal = () => {
      const rem = Number(walkmanState?.sleepRemainingSec) || 0;
      const wrap = h('div', 'wk-sleep-grid');
      if (rem > 0) {
        wrap.appendChild(h('div', 'wk-sleep-status', `Stops playback in ${fmtTime(rem * 1000)}`));
      }
      const row = h('div', 'wk-chip-grid');
      for (const m of [0, 15, 30, 45, 60, 90]) {
        const chip = h('button', 'wk-chip' + (m === 0 && rem > 0 ? ' danger' : ''), m === 0 ? 'Turn Off' : `${m} min`);
        chip.type = 'button';
        chip.addEventListener('click', () => {
          haptic();
          bridge?.walkmanSetSleepTimer?.(m);
          setTimeout(() => { refreshFromNative(); emit('walkman'); closeModal(); }, 60);
        });
        row.appendChild(chip);
      }
      wrap.appendChild(row);
      modalBody.replaceChildren(wrap);
    };

    sleepBtn.addEventListener('click', () => { haptic(); openSleepModal(); });

    // Equalizer Modal
    const openEqModal = () => {
      modalKind = 'eq';
      modalTitle.textContent = 'Equalizer & Bass Boost';
      renderEqModal();
      modalBackdrop.hidden = false;
    };

    const renderEqModal = () => {
      const eq = walkmanState?.eq;
      if (!eq) return;
      const bands = [...(eq.bands || [200, 100, 0, 150, 250])];
      const centers = eq.centers || [60, 230, 910, 3600, 14000];
      const minMb = eq.minMb ?? -1500;
      const maxMb = eq.maxMb ?? 1500;
      let enabled = !!eq.enabled;
      let presetIndex = eq.presetIndex ?? 1;
      let bass = eq.bass ?? 250;

      const pushEq = () => {
        bridge?.walkmanSetEq?.(enabled, presetIndex, JSON.stringify(bands), bass);
        setTimeout(() => { refreshFromNative(); emit('walkman'); }, 50);
      };

      const wrap = h('div', 'wk-eq-wrap');
      const topRow = h('div', 'wk-eq-top');
      const toggleBtn = h('button', 'wk-chip' + (enabled ? ' active' : ''), enabled ? 'EQ: ON' : 'EQ: OFF');
      toggleBtn.type = 'button';
      toggleBtn.addEventListener('click', () => {
        haptic();
        enabled = !enabled;
        toggleBtn.classList.toggle('active', enabled);
        toggleBtn.textContent = enabled ? 'EQ: ON' : 'EQ: OFF';
        pushEq();
      });
      topRow.appendChild(toggleBtn);

      const presetsRow = h('div', 'wk-preset-row');
      for (const p of eq.presets || []) {
        const chip = h('button', 'wk-chip' + (presetIndex === p.idx ? ' active' : ''), p.name);
        chip.type = 'button';
        chip.addEventListener('click', () => {
          haptic();
          enabled = true;
          presetIndex = p.idx;
          (p.bands || []).forEach((v, idx) => { if (idx < bands.length) bands[idx] = v; });
          bass = p.bass ?? bass;
          pushEq();
          renderEqModal();
        });
        presetsRow.appendChild(chip);
      }

      const sliders = h('div', 'wk-eq-sliders');
      bands.forEach((lvl, idx) => {
        const hz = centers[idx] || 0;
        const label = hz >= 1000 ? `${(hz / 1000).toFixed(1).replace(/\.0$/, '')}k` : `${hz}Hz`;
        const dbVal = h('span', 'wk-eq-val', `${(lvl / 100).toFixed(1)} dB`);
        const inp = document.createElement('input');
        inp.type = 'range';
        inp.min = String(minMb);
        inp.max = String(maxMb);
        inp.step = '50';
        inp.value = String(lvl);
        const pct = ((lvl - minMb) / Math.max(1, maxMb - minMb)) * 100;
        inp.style.setProperty('--p', `${pct}%`);
        inp.addEventListener('input', () => {
          const val = Number(inp.value);
          bands[idx] = val;
          presetIndex = -1;
          enabled = true;
          inp.style.setProperty('--p', `${((val - minMb) / Math.max(1, maxMb - minMb)) * 100}%`);
          dbVal.textContent = `${(val / 100).toFixed(1)} dB`;
        });
        inp.addEventListener('change', pushEq);
        sliders.appendChild(h('div', 'wk-eq-row', h('span', 'wk-eq-lbl', label), inp, dbVal));
      });

      const bassVal = h('span', 'wk-eq-val', `${Math.round(bass / 10)}%`);
      const bassInp = document.createElement('input');
      bassInp.type = 'range';
      bassInp.min = '0';
      bassInp.max = '1000';
      bassInp.step = '25';
      bassInp.value = String(bass);
      bassInp.style.setProperty('--p', `${bass / 10}%`);
      bassInp.addEventListener('input', () => {
        bass = Number(bassInp.value);
        bassInp.style.setProperty('--p', `${bass / 10}%`);
        bassVal.textContent = `${Math.round(bass / 10)}%`;
      });
      bassInp.addEventListener('change', pushEq);
      sliders.appendChild(h('div', 'wk-eq-row', h('span', 'wk-eq-lbl', 'Bass'), bassInp, bassVal));

      wrap.append(topRow, presetsRow, sliders);
      modalBody.replaceChildren(wrap);
    };

    eqBtn.addEventListener('click', () => { haptic(); openEqModal(); });

    // Shuffle & Smart Tempo Modal (Shuffle Long Press)
    const openShuffleModal = () => {
      modalKind = 'shuffle';
      modalTitle.textContent = 'Shuffle & Smart Tempo Moods';
      const st = walkmanState || {};
      const activeMood = st.smartTempoLabel || '';
      const isRand = !!st.shuffle && !activeMood;

      const wrap = h('div', 'wk-modal-sections');
      const randRow = h('button', 'wk-opt-row' + (isRand ? ' active' : ''));
      randRow.type = 'button';
      randRow.append(
        h('span', 'wk-opt-ico', '🔀'),
        h('span', 'wk-opt-meta',
          h('b', '', 'Random Shuffle (No Filter)'),
          h('small', '', 'Pure random order across all songs in queue')
        ),
        h('span', 'wk-opt-tag', isRand ? 'ACTIVE' : 'SELECT')
      );
      randRow.addEventListener('click', () => {
        haptic();
        bridge?.walkmanShuffleMode?.('random');
        closeModal();
      });
      wrap.appendChild(randRow);

      const arcsTitle = h('div', 'wk-modal-sec-title', 'SMART TEMPO — TEMPO ARCS');
      wrap.appendChild(arcsTitle);
      const tempoOpts = [
        { id: 'smart:CALM_TO_ENERGETIC', label: 'Slow to Fast (Warm-up)', sub: 'Calm → Groove → High energy', ico: '📈', match: 'Slow → Fast' },
        { id: 'smart:ENERGETIC_TO_CALM', label: 'Fast to Slow (Cool-down)', sub: 'High energy → Groove → Calm', ico: '📉', match: 'Fast → Slow' },
        { id: 'smart:WAVE', label: 'Wave Mood (Flow)', sub: 'Rises & eases smoothly across BPMs', ico: '〰️', match: 'Wave Mood' },
      ];
      for (const opt of tempoOpts) {
        const isAct = activeMood === opt.match;
        const row = h('button', 'wk-opt-row' + (isAct ? ' active' : ''));
        row.type = 'button';
        row.append(
          h('span', 'wk-opt-ico', opt.ico),
          h('span', 'wk-opt-meta', h('b', '', opt.label), h('small', '', opt.sub)),
          h('span', 'wk-opt-tag', isAct ? 'ACTIVE' : 'BUILD')
        );
        row.addEventListener('click', () => {
          haptic();
          bridge?.walkmanShuffleMode?.(opt.id);
          closeModal();
        });
        wrap.appendChild(row);
      }

      wrap.appendChild(h('div', 'wk-modal-sec-title', 'SMART TEMPO — BY MOOD'));
      const moodOpts = [
        { id: 'smart:MOOD_CALM', label: 'Chill & Calm Mood', sub: 'Lower BPM, mellow & acoustic vibe', ico: '🌙', match: 'Chill Mood' },
        { id: 'smart:MOOD_GROOVE', label: 'Groove & Mid-Tempo', sub: 'Balanced mid-tempo rhythm flow', ico: '🎧', match: 'Groove Mood' },
        { id: 'smart:MOOD_PEAK', label: 'High Energy / Peak Mood', sub: 'Fast BPM, upbeat & high energy tracks', ico: '⚡', match: 'Peak Mood' },
      ];
      for (const opt of moodOpts) {
        const isAct = activeMood === opt.match;
        const row = h('button', 'wk-opt-row' + (isAct ? ' active' : ''));
        row.type = 'button';
        row.append(
          h('span', 'wk-opt-ico', opt.ico),
          h('span', 'wk-opt-meta', h('b', '', opt.label), h('small', '', opt.sub)),
          h('span', 'wk-opt-tag', isAct ? 'ACTIVE' : 'BUILD')
        );
        row.addEventListener('click', () => {
          haptic();
          bridge?.walkmanShuffleMode?.(opt.id);
          closeModal();
        });
        wrap.appendChild(row);
      }

      modalBody.replaceChildren(wrap);
      modalBackdrop.hidden = false;
    };

    // Sort Modal (3-dot -> Sort >)
    const openSortModal = () => {
      modalKind = 'sort';
      modalTitle.textContent = 'Sort Tracks';
      const st = walkmanState || {};
      const curBy = st.sortBy || 'TITLE_AZ';
      const curAsc = st.sortAsc !== false;
      activeSortScope = st.sortScope || activeSortScope || 'all';

      const wrap = h('div', 'wk-eq-wrap');
      wrap.appendChild(h('div', 'wk-modal-sec-title', 'CATEGORY'));
      const scopesRow = h('div', 'wk-chip-grid');
      const scopes = [
        { id: 'all', label: 'All Categories' },
        { id: 'queue', label: 'Current Queue' },
        { id: 'playlists', label: 'Playlists' },
        { id: 'library', label: 'Library' },
      ];
      for (const sc of scopes) {
        const chip = h('button', 'wk-chip' + (activeSortScope === sc.id ? ' active' : ''), sc.label);
        chip.type = 'button';
        chip.addEventListener('click', () => {
          haptic();
          activeSortScope = sc.id;
          scopesRow.querySelectorAll('.wk-chip').forEach((c, i) => {
            c.classList.toggle('active', scopes[i].id === sc.id);
          });
        });
        scopesRow.appendChild(chip);
      }
      wrap.appendChild(scopesRow);

      wrap.appendChild(h('div', 'wk-modal-sec-title', 'SORT ORDER'));
      const sortOpts = [
        { by: 'TITLE_AZ', asc: true, label: 'A → Z (Ascending)', sub: 'Alphabetical A to Z', ico: 'A↑' },
        { by: 'TITLE_AZ', asc: false, label: 'Z → A (Descending)', sub: 'Alphabetical Z to A', ico: 'Z↓' },
        { by: 'MOST_PLAYED', asc: false, label: 'Most Played (High → Low)', sub: 'Top played tracks first', ico: '🔥' },
        { by: 'MOST_PLAYED', asc: true, label: 'Least Played (Low → High)', sub: 'Unplayed & rare tracks first', ico: '▶' },
        { by: 'NEWLY_ADDED', asc: false, label: 'Newly Added (Newest First)', sub: 'Latest additions at top', ico: '🆕' },
        { by: 'NEWLY_ADDED', asc: true, label: 'Oldest Added (Oldest First)', sub: 'Earliest additions at top', ico: '⏳' },
      ];
      for (const opt of sortOpts) {
        const isAct = curBy === opt.by && curAsc === opt.asc;
        const row = h('button', 'wk-opt-row' + (isAct ? ' active' : ''));
        row.type = 'button';
        row.append(
          h('span', 'wk-opt-ico', opt.ico),
          h('span', 'wk-opt-meta', h('b', '', opt.label), h('small', '', opt.sub)),
          h('span', 'wk-opt-tag', isAct ? 'ACTIVE' : 'APPLY')
        );
        row.addEventListener('click', () => {
          haptic();
          bridge?.walkmanSetSort?.(opt.by, opt.asc, activeSortScope);
          closeModal();
        });
        wrap.appendChild(row);
      }

      modalBody.replaceChildren(wrap);
      modalBackdrop.hidden = false;
    };

    // Add to Playlist Modal (Button below Heart)
    const openAddToPlaylistModal = () => {
      modalKind = 'addToPlaylist';
      const cur = walkmanState?.current;
      modalTitle.textContent = 'Add to Playlist';
      if (!cur?.uri) {
        modalBody.replaceChildren(h('div', 'wk-modal-empty', 'No track selected right now.'));
        modalBackdrop.hidden = false;
        return;
      }

      const renderAddModal = () => {
        const wrap = h('div', 'wk-modal-sections');
        wrap.appendChild(h('div', 'wk-modal-subtrack', `${cur.title || 'Unknown Track'} · ${cur.artist || 'Unknown Artist'}`));

        const createRow = h('div', 'wk-newpl-row');
        const inp = document.createElement('input');
        inp.type = 'text';
        inp.className = 'wk-newpl-input';
        inp.placeholder = 'New playlist name…';
        inp.maxLength = 60;
        const createBtn = h('button', 'wk-chip active', '+ Create & Add');
        createBtn.type = 'button';
        const doCreate = () => {
          const name = inp.value.trim();
          if (!name) return;
          haptic();
          bridge?.walkmanCreatePlaylist?.(name, cur.uri);
          inp.value = '';
          renderAddModal();
        };
        createBtn.addEventListener('click', doCreate);
        inp.addEventListener('keydown', (e) => { if (e.key === 'Enter') doCreate(); });
        createRow.append(inp, createBtn);
        wrap.appendChild(createRow);

        const isFav = !!(walkmanState?.current?.uri === cur.uri ? walkmanState.current.favorite : cur.favorite);
        const favRow = h('button', 'wk-opt-row' + (isFav ? ' active' : ''));
        favRow.type = 'button';
        favRow.append(
          h('span', 'wk-opt-ico', isFav ? '♥' : '♡'),
          h('span', 'wk-opt-meta', h('b', '', 'Favorites'), h('small', '', 'Smart Favorites collection')),
          h('span', 'wk-opt-tag', isFav ? 'ADDED' : '+ ADD')
        );
        favRow.addEventListener('click', () => {
          haptic();
          bridge?.walkmanToggleTrackInPlaylist?.('smart:favorites', cur.uri);
          if (walkmanState?.current?.uri === cur.uri) walkmanState.current.favorite = !isFav;
          renderAddModal();
        });
        wrap.appendChild(favRow);

        let userPls = [];
        try {
          userPls = JSON.parse(bridge?.walkmanTrackPlaylists?.(cur.uri) || '[]');
        } catch (_) {}

        if (!userPls.length) {
          wrap.appendChild(h('div', 'wk-modal-empty', 'Create a playlist above to add this track.'));
        } else {
          for (const pl of userPls) {
            const row = h('button', 'wk-opt-row' + (pl.hasTrack ? ' active' : ''));
            row.type = 'button';
            row.append(
              h('span', 'wk-opt-ico', '♫'),
              h('span', 'wk-opt-meta',
                h('b', '', pl.name),
                h('small', '', `${pl.count} track${pl.count === 1 ? '' : 's'}`)
              ),
              h('span', 'wk-opt-tag', pl.hasTrack ? 'ADDED' : '+ ADD')
            );
            row.addEventListener('click', () => {
              haptic();
              bridge?.walkmanToggleTrackInPlaylist?.(`user:${pl.id}`, cur.uri);
              renderAddModal();
            });
            wrap.appendChild(row);
          }
        }
        modalBody.replaceChildren(wrap);
      };

      renderAddModal();
      modalBackdrop.hidden = false;
    };

    // Playlists Modal (with Create New Playlist + Track Viewer for Favorites/All Playlists)
    const openPlaylistTracksModal = (pl) => {
      modalKind = 'playlistTracks';
      modalTitle.textContent = pl.name;
      const wrap = h('div', 'wk-modal-sections');
      const barRow = h('div', 'wk-pl-toolbar');
      const backBtn = h('button', 'wk-chip', '← Playlists');
      backBtn.type = 'button';
      backBtn.addEventListener('click', () => { haptic(); openPlaylistsModal(); });
      const playAllBtn = h('button', 'wk-chip active', '▶ Play All');
      playAllBtn.type = 'button';
      barRow.append(backBtn, playAllBtn);
      wrap.appendChild(barRow);

      let tracks = [];
      try {
        tracks = JSON.parse(bridge?.walkmanPlaylistTracks?.(pl.id) || '[]');
      } catch (_) {}

      playAllBtn.disabled = tracks.length === 0;
      playAllBtn.addEventListener('click', () => {
        haptic();
        bridge?.walkmanPlayPlaylistAt?.(pl.id, 0);
        closeModal();
      });

      if (!tracks.length) {
        wrap.appendChild(h('div', 'wk-modal-empty',
          pl.id === 'smart:favorites'
            ? 'No favorite songs yet. Tap ♡ on any track to add it here.'
            : 'This playlist has no tracks yet.'));
      } else {
        for (const tr of tracks) {
          const row = h('div', 'wk-pl-track-row');
          const playPart = h('button', 'wk-opt-row');
          playPart.type = 'button';
          playPart.append(
            h('span', 'wk-opt-ico', String(tr.idx + 1)),
            h('span', 'wk-opt-meta',
              h('b', '', tr.title || 'Unknown Track'),
              h('small', '', `${tr.artist || 'Unknown Artist'}${tr.durationMs > 0 ? ' · ' + fmtTime(tr.durationMs) : ''}`)
            ),
            h('span', 'wk-opt-tag', tr.favorite ? '♥' : '▶')
          );
          playPart.addEventListener('click', () => {
            haptic();
            bridge?.walkmanPlayPlaylistAt?.(pl.id, tr.idx);
            closeModal();
          });
          row.appendChild(playPart);
          if (pl.kind === 'user') {
            const rmBtn = h('button', 'wk-pl-rm', '✕');
            rmBtn.type = 'button';
            rmBtn.title = 'Remove from playlist';
            rmBtn.addEventListener('click', () => {
              haptic();
              bridge?.walkmanToggleTrackInPlaylist?.(pl.id, tr.uri);
              openPlaylistTracksModal(pl);
            });
            row.appendChild(rmBtn);
          }
          wrap.appendChild(row);
        }
      }
      modalBody.replaceChildren(wrap);
    };

    const openPlaylistsModal = () => {
      modalKind = 'playlists';
      modalTitle.textContent = 'Playlists & Mixes';
      const wrap = h('div', 'wk-modal-sections');

      const createRow = h('div', 'wk-newpl-row');
      const inp = document.createElement('input');
      inp.type = 'text';
      inp.className = 'wk-newpl-input';
      inp.placeholder = 'Create new playlist…';
      inp.maxLength = 60;
      const createBtn = h('button', 'wk-chip active', '+ Create');
      createBtn.type = 'button';
      const doCreate = () => {
        const name = inp.value.trim();
        if (!name) return;
        haptic();
        bridge?.walkmanCreatePlaylist?.(name, '');
        openPlaylistsModal();
      };
      createBtn.addEventListener('click', doCreate);
      inp.addEventListener('keydown', (e) => { if (e.key === 'Enter') doCreate(); });
      createRow.append(inp, createBtn);
      wrap.appendChild(createRow);

      let items = [];
      try {
        const raw = bridge?.walkmanPlaylists?.() || '[]';
        items = JSON.parse(raw);
      } catch (_) {}

      if (!items.length) {
        wrap.appendChild(h('div', 'wk-modal-empty', 'No playlists found yet. Create one above or scan local music.'));
      } else {
        for (const pl of items) {
          const row = h('div', 'wk-pl-track-row');
          const openPart = h('button', 'wk-opt-row');
          openPart.type = 'button';
          const ico = h('span', 'wk-opt-ico', pl.id === 'smart:favorites' ? '♥' : pl.kind === 'smart' ? '✦' : '♫');
          const meta = h('span', 'wk-opt-meta',
            h('b', '', pl.name),
            h('small', '', `${pl.count} track${pl.count === 1 ? '' : 's'}`)
          );
          const viewTag = h('span', 'wk-opt-tag', 'VIEW ›');
          openPart.append(ico, meta, viewTag);
          openPart.addEventListener('click', () => {
            haptic();
            openPlaylistTracksModal(pl);
          });
          row.appendChild(openPart);

          const playBtn = h('button', 'wk-chip wk-pl-play', '▶');
          playBtn.type = 'button';
          playBtn.disabled = pl.count === 0;
          playBtn.title = `Play ${pl.name}`;
          playBtn.addEventListener('click', () => {
            haptic();
            bridge?.walkmanPlayPlaylist?.(pl.id);
            closeModal();
          });
          row.appendChild(playBtn);
          wrap.appendChild(row);
        }
      }
      modalBody.replaceChildren(wrap);
      modalBackdrop.hidden = false;
    };

    // Progress scrubber
    const canScrub = () => (Number(walkmanState?.durationMs) || 0) > 0;
    const msFrom = (clientX) => {
      const r = bar.getBoundingClientRect();
      const dur = Number(walkmanState?.durationMs) || 0;
      return Math.round(Math.min(1, Math.max(0, (clientX - r.left) / Math.max(1, r.width))) * dur);
    };
    const paintProgress = (ms, dur) => {
      const pct = dur > 0 ? Math.min(100, Math.max(0, (ms / dur) * 100)) : 0;
      if (Math.abs(pct - lastPct) >= 0.15 || scrub) {
        lastPct = pct;
        fill.style.width = `${pct}%`;
        if (scrub) bar.style.setProperty('--tip', `${pct}%`);
      }
      const posSec = Math.floor(ms / 1000);
      if (posSec !== lastPosSec || !lastPosKnown || scrub) {
        lastPosSec = posSec;
        lastPosKnown = true;
        const txt = fmtTime(ms);
        posEl.textContent = txt;
        if (scrub) tip.textContent = txt;
      }
      const durSec = Math.floor(dur / 1000);
      if (durSec !== lastDurSec) {
        lastDurSec = durSec;
        durEl.textContent = fmtTime(dur);
      }
    };
    const dropBar = holdDrag(bar, {
      start: (x) => {
        if (!canScrub()) return false;
        scrub = { ms: msFrom(x) };
        bar.classList.add('scrubbing');
        paintProgress(scrub.ms, walkmanState.durationMs);
      },
      move: (x) => {
        if (!scrub) return;
        scrub.ms = msFrom(x);
        paintProgress(scrub.ms, walkmanState.durationMs);
      },
      end: () => {
        if (!scrub) return;
        const ms = scrub.ms;
        scrub = null;
        bar.classList.remove('scrubbing');
        if (walkmanState) { walkmanState.positionMs = ms; walkmanState.receivedAt = performance.now(); }
        sendAction('seek', ms);
      },
      cancel: () => {
        scrub = null;
        bar.classList.remove('scrubbing');
      },
    });

    // Volume slider + Mute
    const paintVol = (v, muted) => {
      const safe = Number.isFinite(v) ? Math.min(100, Math.max(0, Math.round(v))) : 0;
      volRange.value = String(safe);
      volRange.style.setProperty('--p', `${safe}%`);
      volVal.textContent = String(safe);
      box.classList.toggle('muted-on', !!muted);
    };
    const volGuard = q('.wk-vol-guard');
    const volFrom = (x) => {
      if (!Number.isFinite(x)) return null;
      const r = volRange.getBoundingClientRect();
      const usable = Math.max(1, r.width - 16);
      return Math.round(Math.min(1, Math.max(0, (x - r.left - 8) / usable)) * 100);
    };
    let dragVol = null;
    const dropVol = holdDrag(volGuard, {
      instant: true,
      start: (x) => {
        const v = volFrom(x);
        if (v === null) return false;
        audioHoldUntil = performance.now() + 2000;
        dragVol = v;
        paintVol(v, v === 0);
        clearTimeout(volTimer);
        volTimer = setTimeout(() => bridge?.walkmanVolume?.(v), 40);
      },
      move: (x) => {
        const v = volFrom(x);
        if (v === null) return;
        audioHoldUntil = performance.now() + 2000;
        dragVol = v;
        paintVol(v, v === 0);
        clearTimeout(volTimer);
        volTimer = setTimeout(() => bridge?.walkmanVolume?.(v), 40);
      },
      end: () => {
        const v = dragVol;
        dragVol = null;
        if (!Number.isFinite(v)) return;
        audioHoldUntil = performance.now() + 1500;
        clearTimeout(volTimer);
        paintVol(v, v === 0);
        bridge?.walkmanVolume?.(v);
      },
      cancel: () => { dragVol = null; },
    });
    q('.wk-mute-btn').addEventListener('click', () => {
      haptic();
      audioHoldUntil = 0;
      lastAudioSyncAt = 0;
      bridge?.walkmanMute?.();
      syncAudio(true);
    });
    const syncAudio = (force = false) => {
      const now = performance.now();
      if (now < audioHoldUntil || !bridge?.walkmanAudio) return;
      if (!force && now - lastAudioSyncAt < 2000) return;
      lastAudioSyncAt = now;
      try {
        const a = JSON.parse(bridge.walkmanAudio() || 'null');
        if (a) paintVol(a.volume ?? 50, !!a.muted);
      } catch (_) {}
    };

    // Permission / Play All quick action in queue header
    qAction.addEventListener('click', () => {
      haptic();
      if (!walkmanState?.hasPermission) {
        bridge?.walkmanRequestPermission?.();
      } else if (walkmanState?.hasFullStorageAccess === false && (walkmanState?.libraryCount || 0) === 0) {
        bridge?.walkmanRequestAllFiles?.();
      } else {
        sendAction('playAll');
      }
    });

    // Single delegated queue click handler (O(1) listeners regardless of library size)
    qList.addEventListener('click', (e) => {
      const row = e.target.closest('.wk-q-item');
      if (!row) return;
      const idx = Number(row.dataset.idx);
      if (Number.isFinite(idx) && idx >= 0) sendAction('playIndex', idx);
    });

    const spacer = h('div', 'wk-q-spacer');

    const paintVisibleQueue = (effectivePlaying, force = false) => {
      const total = cachedQueue.length;
      if (!total) return;
      const vpH = qList.clientHeight || 280;
      const scrollTop = qList.scrollTop || 0;
      const start = Math.max(0, Math.floor(scrollTop / ROW_STEP) - BUFFER_ROWS);
      const end = Math.min(total - 1, Math.ceil((scrollTop + vpH) / ROW_STEP) + BUFFER_ROWS);
      if (!force && start === qWinStart && end === qWinEnd) return;
      qWinStart = start;
      qWinEnd = end;
      spacer.style.height = `${total * ROW_STEP}px`;

      const frag = document.createDocumentFragment();
      for (let p = start; p <= end; p++) {
        const item = cachedQueue[p];
        const isCur = activeQueueCurIdx >= 0 ? item.idx === activeQueueCurIdx : !!item.current;
        const row = h('button', 'wk-q-item' + (isCur ? ' current' : '') + (isCur && effectivePlaying ? ' active' : ''));
        row.type = 'button';
        row.dataset.idx = String(item.idx);
        row.dataset.pos = String(p);
        row.style.transform = `translate3d(0, ${p * ROW_STEP}px, 0)`;
        const displayNum = (item.pos ?? p) + 1;
        const num = h('span', 'wk-q-num', isCur ? (effectivePlaying ? '▸' : '⏸') : String(displayNum));
        const subText = item.folder && item.folder !== 'Unknown'
          ? `${item.artist || 'Unknown Artist'} · ${item.folder}`
          : (item.artist || 'Unknown Artist');
        const info = h('span', 'wk-q-info',
          h('b', '', item.title),
          h('small', '', subText)
        );
        const fav = h('span', 'wk-q-fav' + (item.favorite ? ' on' : ''), item.favorite ? '♥' : '');
        const dur = h('span', 'wk-q-dur', item.durationMs > 0 ? fmtTime(item.durationMs) : '');
        row.append(num, info, fav, dur);
        frag.appendChild(row);
      }
      spacer.replaceChildren(frag);
      if (spacer.parentNode !== qList) qList.replaceChildren(spacer);
    };

    qList.addEventListener('scroll', () => {
      if (qScrollRaf || !cachedQueue.length) return;
      qScrollRaf = requestAnimationFrame(() => {
        qScrollRaf = 0;
        const st = walkmanState;
        const playing = !!(performance.now() < playHoldUntil ? playHoldWant : (st?.playWhenReady ?? st?.isPlaying));
        paintVisibleQueue(playing);
      });
    }, { passive: true });

    const scrollCurrentIntoView = () => {
      if (!cachedQueue.length || activeQueueCurIdx < 0) return;
      const curPos = cachedQueue.findIndex((item) => item.idx === activeQueueCurIdx);
      if (curPos < 0) return;
      const vpH = qList.clientHeight || 280;
      const top = curPos * ROW_STEP;
      const bot = top + ROW_STEP;
      if (top < qList.scrollTop) qList.scrollTop = top;
      else if (bot > qList.scrollTop + vpH) qList.scrollTop = bot - vpH;
    };

    const renderQueue = (st, effectivePlaying) => {
      const ver = st?.queueVer ?? -1;
      const nextCurIdx = Number.isInteger(st?.currentIdx) ? st.currentIdx : -1;

      if (Array.isArray(st?.queue)) {
        cachedQueue = st.queue;
      } else if (ver !== activeQueueVer) {
        try {
          cachedQueue = JSON.parse(bridge?.walkmanQueue?.() || '[]');
        } catch (_) {
          cachedQueue = [];
        }
      }

      if (!st?.hasPermission) {
        qCount.textContent = 'Permission needed';
        qAction.textContent = 'Grant Access';
        qAction.hidden = false;
      } else if (st?.scanning) {
        qCount.textContent = 'Scanning music…';
        qAction.hidden = true;
      } else if (st?.tempoBuilding) {
        qCount.textContent = 'Analyzing Smart Tempo…';
        qAction.hidden = true;
      } else {
        const suffix = st?.smartTempoLabel ? ` · ${st.smartTempoLabel}` : st?.shuffle ? ' · Shuffled' : '';
        qCount.textContent = cachedQueue.length ? `${cachedQueue.length} in queue${suffix}` : `${st?.libraryCount || 0} songs`;
        if (st?.libraryCount > 0 && cachedQueue.length === 0) {
          qAction.textContent = 'Play All';
          qAction.hidden = false;
        } else if (st?.hasFullStorageAccess === false && (st?.libraryCount || 0) === 0) {
          qAction.textContent = 'Full Storage';
          qAction.hidden = false;
        } else {
          qAction.hidden = true;
        }
      }

      if (!cachedQueue.length) {
        activeQueueVer = ver;
        activeQueueCurIdx = -1;
        qWinStart = qWinEnd = -1;
        const msg = !st?.hasPermission
          ? 'Allow audio permission to list and play your offline music library.'
          : st?.libraryCount > 0
            ? 'Queue is empty. Tap Play All or pick a playlist from ⋮'
            : 'No offline tracks found yet. Tap ⋮ → Scan Local Music or open App.';
        qList.replaceChildren(h('div', 'wk-q-empty', msg));
        return;
      }

      if (ver !== -1 && ver === activeQueueVer && spacer.parentNode === qList) {
        if (nextCurIdx !== activeQueueCurIdx) {
          const prevIdx = activeQueueCurIdx;
          activeQueueCurIdx = nextCurIdx;
          scrollCurrentIntoView();
          paintVisibleQueue(effectivePlaying, true);
          if (prevIdx !== nextCurIdx) {
            const curRow = spacer.querySelector(`.wk-q-item[data-idx="${nextCurIdx}"]`);
            if (curRow) {
              curRow.classList.add('current');
              curRow.classList.toggle('active', effectivePlaying);
            }
          }
        } else {
          const curRow = spacer.querySelector('.wk-q-item.current');
          if (curRow) {
            curRow.classList.toggle('active', effectivePlaying);
            const numEl = curRow.querySelector('.wk-q-num');
            if (numEl) numEl.textContent = effectivePlaying ? '▸' : '⏸';
          }
        }
        return;
      }

      activeQueueVer = ver;
      activeQueueCurIdx = nextCurIdx >= 0 ? nextCurIdx : cachedQueue.find((x) => x.current)?.idx ?? -1;
      qWinStart = qWinEnd = -1;
      scrollCurrentIntoView();
      paintVisibleQueue(effectivePlaying, true);
    };

    const render = () => {
      const st = walkmanState || refreshFromNative();
      if (!st) return;

      const nativeReady = !!(st.playWhenReady ?? st.isPlaying);
      if (performance.now() < playHoldUntil && nativeReady !== playHoldWant) {
        // Keep optimistic play/pause feedback while binder catches up
      } else {
        playHoldUntil = 0;
      }
      const effectivePlaying = performance.now() < playHoldUntil ? playHoldWant : nativeReady;

      box.classList.toggle('playing', effectivePlaying);
      fmtEl.textContent = (st.formatBadge || 'OFFLINE') + (st.smartTempoLabel ? ` · ${st.smartTempoLabel}` : '');

      // Output route button
      const outKind = st.activeOutputKind || 'SPEAKER';
      const outLabel = st.activeOutputRoute || 'Phone Speaker';
      const outKey = `${outKind}|${outLabel}`;
      if (outKey !== lastOutKey) {
        lastOutKey = outKey;
        outIco.innerHTML = OUTPUT_ICONS[outKind] || OUTPUT_ICONS.SPEAKER;
        outLbl.textContent = outLabel;
      }

      // Track hero
      const cur = st.current;
      if (cur) {
        titleEl.textContent = cur.title || 'Unknown Track';
        artistEl.textContent = cur.artist || 'Unknown Artist';
        albumEl.textContent = cur.album || '';
        favBtn.classList.toggle('on', !!cur.favorite);
        addPlBtn.disabled = !cur.uri;
        if (cur.artKey && cur.artKey !== loadedArtKey) {
          loadedArtKey = cur.artKey;
          img.classList.remove('on');
          if (isAndroidAssets && cur.uri) {
            img.src = `/walkman-art?uri=${encodeURIComponent(cur.uri)}&artUri=${encodeURIComponent(cur.artUri || '')}`;
          } else {
            try {
              const url = bridge?.walkmanArtwork?.(cur.uri || '', cur.artUri || '') || '';
              if (url) img.src = url; else img.removeAttribute('src');
            } catch (_) { img.removeAttribute('src'); }
          }
        }
      } else {
        titleEl.textContent = st.hasPermission ? 'Walkman Ready' : 'Permission Needed';
        artistEl.textContent = st.libraryCount > 0 ? `${st.libraryCount} offline tracks ready` : 'Open ⋮ → Playlists or App';
        albumEl.textContent = '';
        favBtn.classList.remove('on');
        addPlBtn.disabled = true;
        if (loadedArtKey) { loadedArtKey = ''; img.classList.remove('on'); img.removeAttribute('src'); }
      }

      // Controls state
      shufBtn.classList.toggle('on', !!st.shuffle || !!st.smartTempoLabel);
      eqBtn.classList.toggle('on', !!st.eq?.enabled);
      const rem = Number(st.sleepRemainingSec) || 0;
      sleepBtn.classList.toggle('on', rem > 0);
      sleepLbl.textContent = rem > 0 ? fmtTime(rem * 1000) : 'Sleep';

      const sortKey = `${st.sortBy || 'TITLE_AZ'}:${st.sortAsc !== false}`;
      ddSort.textContent = `Sort: ${SORT_LABELS[sortKey] || 'A–Z ↑'}`;
      ddRepeat.textContent = REPEAT_LABELS[st.repeat] || REPEAT_LABELS[0];
      ddSpeed.textContent = `Speed: ${(Number(st.speed) || 1).toFixed(2).replace(/\.00$/, '.0').replace(/(\.\d)0$/, '$1')}x`;
      if (ddAllFiles) ddAllFiles.hidden = st.hasFullStorageAccess !== false;

      if (!scrub) paintProgress(livePosMs(st), Number(st.durationMs) || 0);
      renderQueue(st, effectivePlaying);
      syncAudio(false);

      if (modalKind === 'sleep') renderSleepModal();
    };

    const onFast = () => {
      const st = walkmanState;
      if (st && !scrub && st.isPlaying) {
        paintProgress(livePosMs(st), Number(st.durationMs) || 0);
      }
      if (st && st.sleepRemainingSec > 0 && modalKind === 'sleep') renderSleepModal();
    };

    refreshFromNative();
    render();

    return {
      update(kind) {
        if (kind === 'fast') onFast();
        else render();
      },
      destroy() {
        clearTimeout(volTimer);
        clearTimeout(shufTimer);
        cancelAnimationFrame(qScrollRaf);
        dropBar?.();
        dropVol?.();
        document.removeEventListener('click', onDocClick);
      },
    };
  },
};
