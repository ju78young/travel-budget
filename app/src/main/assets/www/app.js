/* 여행비 정산기 — 화면 그리기와 버튼 처리.
   계산·저장은 안드로이드(Kotlin)가 하고, 이 파일은 받은 JSON 을 그리기만 한다.

   다만 안드로이드 다리가 없거나 호출이 실패해도 화면이 '불러오는 중…' 에 멈추지 않도록
   같은 일을 하는 JS 저장소(Local)와 JS 문자 파서를 함께 둔다.
   다리가 정상이면 Kotlin 쪽을, 아니면 Local 을 쓴다(Local 은 기기 브라우저 저장소에 기록). */
(function () {
  'use strict';

  var appEl = document.getElementById('app');
  var sheetRoot = document.getElementById('sheetRoot');
  var viewerRoot = document.getElementById('viewerRoot');
  var toastEl = document.getElementById('toast');
  var state = null;
  var toastTimer = null;

  // 'bridge' = 안드로이드(Kotlin) 다리, 'local' = 이 파일 안의 저장소, 'preview' = 미리보기 상태
  var MODE = 'unknown';
  var bridgeError = '';
  var lastSms = '';

  // 지금 열린 시트의 사진 상태
  var sheetPhotos = [];
  var sheetOriginal = [];
  var sheetSaved = false;

  // 사진 크게 보기 상태
  var viewer = null;
  var pdfChoice = { scope: 'all', date: '', photos: false };

  // ------------------------------------------------------------ 날짜 도우미

  var WEEKDAYS = ['월', '화', '수', '목', '금', '토', '일'];
  var DAY_MS = 86400000;

  function pad2(n) { return (n < 10 ? '0' : '') + n; }

  function isoOf(d) { return d.getFullYear() + '-' + pad2(d.getMonth() + 1) + '-' + pad2(d.getDate()); }

  function parseIso(s) {
    var p = String(s || '').split('-');
    if (p.length !== 3) return null;
    var y = Number(p[0]), m = Number(p[1]), d = Number(p[2]);
    if (!y || !m || !d) return null;
    var date = new Date(y, m - 1, d);
    if (date.getFullYear() !== y || date.getMonth() !== m - 1 || date.getDate() !== d) return null;
    return date;
  }

  function addDays(d, n) { return new Date(d.getFullYear(), d.getMonth(), d.getDate() + n); }

  function weekdayKo(d) { return WEEKDAYS[(d.getDay() + 6) % 7]; }

  function mmddOf(d) { return (d.getMonth() + 1) + '/' + pad2(d.getDate()); }

  function periodLabel(startIso, endIso) {
    var a = parseIso(startIso), b = parseIso(endIso);
    if (!a || !b) return '';
    return mmddOf(a) + '(' + weekdayKo(a) + ') ~ ' + mmddOf(b) + '(' + weekdayKo(b) + ')';
  }

  function daysBetween(a, b) { return Math.round((b.getTime() - a.getTime()) / DAY_MS); }

  function todayDate() {
    var n = new Date();
    return new Date(n.getFullYear(), n.getMonth(), n.getDate());
  }

  // ------------------------------------------------------------ 다리

  /**
   * 안드로이드 WebView 의 자바 다리(addJavascriptInterface)는 메서드의 수신자(this)가
   * 주입된 객체 그 자신일 때만 실행된다. 수신자를 떼어 apply(null, ...) 처럼 부르면
   * Chromium 이 "Java bridge method can't be invoked on a non-injected object" 를 던진다.
   * 그래서 반드시 다리 자신을 수신자로 넘긴다.
   */
  function callBridge(name, args) {
    var bridge = window.TripBridge;
    if (bridge && typeof bridge[name] === 'function') {
      var raw = bridge[name].apply(bridge, args || []);
      return raw ? JSON.parse(raw) : null;
    }
    if (window.PreviewBridge && typeof window.PreviewBridge.call === 'function') {
      return window.PreviewBridge.call(name, args || []);
    }
    return null;
  }

  function call(name, args) {
    if (MODE === 'local') return localCall(name, args);
    if (MODE === 'preview') {
      try {
        var preview = callBridge(name, args);
        if (preview) return preview;
      } catch (e) { /* 미리보기에는 다리가 없다 */ }
      return localCall(name, args);
    }
    try {
      var result = callBridge(name, args);
      if (result) { MODE = 'bridge'; return result; }
    } catch (e) {
      bridgeError = String((e && e.message) || e);
      console.error('bridge ' + name + ' 실패', e);
      // 이미 다리로 동작 중이면 이 호출만 실패로 알린다(빈 저장소로 갈아타 기록을 감추지 않는다)
      if (MODE === 'bridge') return null;
      MODE = 'local';
      return localCall(name, args);
    }
    if (MODE === 'bridge') return null;
    MODE = 'local';
    return localCall(name, args);
  }

  function applyState(next) {
    if (!next || !next.ok) return;
    state = next;
    render();
  }

  function photosCsv(list) {
    return (list || []).map(function (p) { return p && p.name ? p.name : String(p || ''); })
      .filter(function (n) { return !!n; }).join(';');
  }

  // ------------------------------------------------------------ JS 저장소(폴백)
  // Kotlin 의 TripBook/StateJson/CardSmsParser 와 같은 결과를 내는 축소판.

  var Local = (function () {
    var KEY = 'trip.local.v2';
    var db = null;

    function blank() { return { selected: '', trips: [], entries: [], docs: [] }; }

    function load() {
      if (db) return db;
      db = blank();
      try {
        var raw = window.localStorage ? window.localStorage.getItem(KEY) : null;
        if (raw) {
          var saved = JSON.parse(raw);
          if (saved && typeof saved === 'object') {
            if (typeof saved.selected === 'string') db.selected = saved.selected;
            if (Array.isArray(saved.trips)) db.trips = saved.trips;
            if (Array.isArray(saved.entries)) db.entries = saved.entries;
            if (Array.isArray(saved.docs)) db.docs = saved.docs;
          }
        }
      } catch (e) {
        console.warn('브라우저 저장소를 쓸 수 없어 메모리에만 기록합니다', e);
      }
      return db;
    }

    function save() {
      try {
        if (window.localStorage) window.localStorage.setItem(KEY, JSON.stringify(db));
      } catch (e) { /* 메모리에만 남긴다 */ }
    }

    function newId() {
      return Math.random().toString(16).slice(2, 10) + Math.random().toString(16).slice(2, 6);
    }

    function tripById(id) {
      for (var i = 0; i < db.trips.length; i++) if (db.trips[i].id === id) return db.trips[i];
      return null;
    }

    function currentTrip() {
      return tripById(db.selected) || db.trips[0] || null;
    }

    function ensureSeed() {
      if (currentTrip()) return currentTrip();
      var t = todayDate();
      return addTrip('제주여행', isoOf(t), isoOf(addDays(t, 2)));
    }

    function orderDates(a, b) {
      return (parseIso(a) > parseIso(b)) ? [b, a] : [a, b];
    }

    function addTrip(name, start, end) {
      var o = orderDates(start, end);
      var trip = { id: newId(), name: String(name || '').trim() || '새 여행', start: o[0], end: o[1] };
      db.trips.push(trip);
      db.selected = trip.id;
      save();
      return trip;
    }

    function updateTrip(id, name, start, end) {
      var trip = tripById(id);
      if (!trip) return false;
      var o = orderDates(start, end);
      var n = String(name || '').trim();
      if (n) trip.name = n;
      trip.start = o[0];
      trip.end = o[1];
      save();
      return true;
    }

    function deleteTrip(id) {
      if (!tripById(id)) return false;
      db.trips = db.trips.filter(function (t) { return t.id !== id; });
      db.entries = db.entries.filter(function (e) { return e.tripId !== id; });
      db.docs = db.docs.filter(function (d) { return d.tripId !== id; });
      if (db.selected === id) db.selected = db.trips.length ? db.trips[db.trips.length - 1].id : '';
      save();
      return true;
    }

    function selectTrip(id) {
      if (!tripById(id)) return false;
      db.selected = id;
      save();
      return true;
    }

    function entriesOf(tripId) {
      return db.entries.filter(function (e) { return e.tripId === tripId; });
    }

    function docsOf(tripId) {
      return db.docs.filter(function (d) { return d.tripId === tripId; })
        .sort(function (a, b) { return (a.added || '') < (b.added || '') ? 1 : -1; });
    }

    function photoObjects(csv) {
      return String(csv || '').split(';')
        .map(function (n) { return n.trim(); })
        .filter(function (n) { return !!n; })
        .map(function (n) { return { name: n, url: '', thumb: '' }; });
    }

    function addEntry(dateKey, place, amount, method, memo, time, photos) {
      var trip = currentTrip();
      var v = Number(amount) || 0;
      var d = parseIso(dateKey);
      if (!trip || v <= 0 || !d) return null;
      var entry = {
        id: newId(),
        tripId: trip.id,
        date: isoOf(d),
        place: String(place || '').trim(),
        amount: v,
        method: method === 'cash' ? 'cash' : 'card',
        memo: String(memo || '').trim(),
        time: String(time || ''),
        photos: photoObjects(photos)
      };
      db.entries.push(entry);
      save();
      return entry;
    }

    function updateEntry(id, dateKey, place, amount, method, memo, time, photos) {
      var v = Number(amount) || 0;
      var d = parseIso(dateKey);
      if (!d || v <= 0) return false;
      for (var i = 0; i < db.entries.length; i++) {
        if (db.entries[i].id !== id) continue;
        db.entries[i].date = isoOf(d);
        db.entries[i].place = String(place || '').trim();
        db.entries[i].amount = v;
        db.entries[i].method = method === 'cash' ? 'cash' : 'card';
        db.entries[i].memo = String(memo || '').trim();
        db.entries[i].time = String(time || '');
        db.entries[i].photos = photoObjects(photos);
        save();
        return true;
      }
      return false;
    }

    function deleteEntry(id) {
      var before = db.entries.length;
      db.entries = db.entries.filter(function (e) { return e.id !== id; });
      save();
      return db.entries.length !== before;
    }

    function tripSummary(trip, today) {
      if (!trip) return null;
      var list = entriesOf(trip.id);
      var total = 0, card = 0, cash = 0;
      for (var i = 0; i < list.length; i++) {
        var amt = Number(list[i].amount) || 0;
        total += amt;
        if (list[i].method === 'cash') cash += amt; else card += amt;
      }

      var start = parseIso(trip.start) || today;
      var end = parseIso(trip.end) || today;
      var dayCount = Math.max(1, daysBetween(start, end) + 1);
      var phase = (today < start) ? 'upcoming' : (today > end ? 'past' : 'ongoing');
      var elapsed = phase === 'upcoming' ? 0 : (phase === 'past' ? dayCount : daysBetween(start, today) + 1);
      var perDay = elapsed > 0 ? Math.floor(total / elapsed) : 0;

      var todayIso = isoOf(today);
      var todaySpent = 0;
      for (var k = 0; k < list.length; k++) if (list[k].date === todayIso) todaySpent += Number(list[k].amount) || 0;

      var byDate = {};
      for (var j = 0; j < list.length; j++) {
        var key = list[j].date;
        if (!byDate[key]) byDate[key] = [];
        byDate[key].push(list[j]);
      }
      var dates = Object.keys(byDate).sort().reverse();

      var days = dates.map(function (dateKey) {
        var dayList = byDate[dateKey].slice();
        dayList.sort(function (a, b) {
          var ab = (a.time || '') === '' ? 1 : 0;
          var bb = (b.time || '') === '' ? 1 : 0;
          if (ab !== bb) return ab - bb;
          if ((a.time || '') !== (b.time || '')) return (a.time || '') < (b.time || '') ? -1 : 1;
          return 0;
        });
        var d = parseIso(dateKey);
        var no = d ? daysBetween(start, d) + 1 : 0;
        if (no < 1 || no > dayCount) no = 0;
        var dayTotal = 0, dayCard = 0, dayCash = 0;
        for (var m = 0; m < dayList.length; m++) {
          var v = Number(dayList[m].amount) || 0;
          dayTotal += v;
          if (dayList[m].method === 'cash') dayCash += v; else dayCard += v;
        }
        return {
          date: dateKey,
          mmdd: d ? mmddOf(d) : dateKey,
          weekday: d ? weekdayKo(d) : '',
          dayNo: no,
          total: dayTotal,
          card: dayCard,
          cash: dayCash,
          isToday: dateKey === todayIso,
          entries: dayList.map(function (e) {
            return {
              id: e.id,
              date: e.date,
              place: e.place || '',
              amount: Number(e.amount) || 0,
              method: e.method === 'cash' ? 'cash' : 'card',
              methodLabel: e.method === 'cash' ? '현금' : '카드',
              memo: e.memo || '',
              time: e.time || '',
              photos: e.photos || []
            };
          })
        };
      });

      return {
        trip: trip, total: total, card: card, cash: cash, count: list.length,
        perDay: perDay, todaySpent: todaySpent, elapsed: elapsed, phase: phase, days: days
      };
    }

    function buildState() {
      load();
      ensureSeed();
      var today = todayDate();
      var trip = currentTrip();
      var s = tripSummary(trip, today);

      var root = {
        ok: true,
        today: isoOf(today),
        todayLabel: (today.getMonth() + 1) + '월 ' + today.getDate() + '일 ' + weekdayKo(today) + '요일',
        appVersion: '1.0.0-local',
        trip: null,
        total: 0, card: 0, cash: 0, count: 0, perDay: 0,
        todaySpent: 0, dayNo: 0, phase: 'none',
        days: [], docs: [],
        trips: [],
        entryCount: db.entries.length
      };

      root.trips = db.trips.map(function (t) {
        var ts = tripSummary(t, today);
        return {
          id: t.id, name: t.name, period: periodLabel(t.start, t.end),
          start: t.start, end: t.end,
          total: ts ? ts.total : 0, count: ts ? ts.count : 0,
          selected: !!trip && t.id === trip.id
        };
      });

      if (!s) return root;

      var start = parseIso(trip.start), end = parseIso(trip.end);
      root.trip = {
        id: trip.id, name: trip.name, start: trip.start, end: trip.end,
        startLabel: start ? mmddOf(start) : trip.start,
        endLabel: end ? mmddOf(end) : trip.end,
        period: periodLabel(trip.start, trip.end),
        dayCount: Math.max(1, daysBetween(start || today, end || today) + 1)
      };
      root.total = s.total;
      root.card = s.card;
      root.cash = s.cash;
      root.count = s.count;
      root.perDay = s.perDay;
      root.todaySpent = s.todaySpent;
      root.dayNo = s.phase === 'ongoing' ? s.elapsed : 0;
      root.phase = s.phase;
      root.days = s.days;
      root.docs = docsOf(trip.id).map(function (d) {
        return {
          id: d.id, name: d.name, fileName: d.fileName,
          size: d.size || 0, sizeLabel: sizeLabel(d.size), added: d.added || ''
        };
      });
      return root;
    }

    function sizeLabel(bytes) {
      var b = Number(bytes) || 0;
      if (b <= 0) return '';
      if (b < 1024) return b + 'B';
      if (b < 1048576) return Math.round(b / 1024) + 'KB';
      return (b / 1048576).toFixed(1) + 'MB';
    }

    // ---------------- 문자 파서 (CardSmsParser 축소판)

    var BAD_AMOUNT_BEFORE = ['잔액', '누적', '잔여', '한도', '포인트', '적립', '합계', '총액', '이용가능', '가능금액'];

    var KEYWORDS = ['Web발신', 'web발신', 'WEB발신', '웹발신', '승인취소', '부분취소', '매입취소',
      '승인번호', '승인', '취소', '거절', '일시불', '할부', '무이자', '유이자',
      '국내', '해외', '정상', '결제', '이용', '완료', '사용내역', '내역', '금액',
      '잔액', '누적', '포인트', '한도', '알림', '안내', '입니다', '님',
      '체크카드', '신용카드', '법인카드', '개인카드', '직불카드', '체크', '카드'];

    var ISSUERS = ['신한카드', '삼성카드', '현대카드', '국민카드', 'KB국민카드', '롯데카드', '하나카드',
      '우리카드', '농협카드', 'NH카드', '비씨카드', 'BC카드', 'IBK카드', '기업카드',
      '카카오뱅크', '카카오카드', '토스뱅크', '토스카드', '케이뱅크', '씨티카드',
      '우체국카드', '새마을금고', '수협카드', '광주카드', '전북카드', '제주카드'];

    var ISSUER_SHORT = ['신한', '삼성', '현대', '국민', '롯데', '하나', '우리', '농협', '비씨', 'BC', 'NH', 'KB', 'IBK'];

    function normalizeSms(raw) {
      return String(raw || '')
        .replace(/\u00A0/g, ' ')
        .replace(/　/g, ' ')
        .replace(/，/g, ',')
        .replace(/．/g, '.')
        .replace(/：/g, ':')
        .replace(/\r\n/g, '\n')
        .replace(/\r/g, '\n');
    }

    function replaceAll(text, needle, repl) {
      if (!needle) return text;
      return text.split(needle).join(repl);
    }

    function containsAny(text, list) {
      for (var i = 0; i < list.length; i++) if (text.indexOf(list[i]) >= 0) return true;
      return false;
    }

    function safeDate(y, m, d) {
      if (y < 1900 || y > 2200 || m < 1 || m > 12 || d < 1 || d > 31) return null;
      var date = new Date(y, m - 1, d);
      if (date.getFullYear() !== y || date.getMonth() !== m - 1 || date.getDate() !== d) return null;
      return date;
    }

    function resolveYear(month, day, today) {
      var thisYear = safeDate(today.getFullYear(), month, day);
      if (!thisYear) return null;
      var diff = daysBetween(today, thisYear);
      var candidate;
      if (diff > 180) candidate = safeDate(today.getFullYear() - 1, month, day) || thisYear;
      else if (-diff > 300) candidate = safeDate(today.getFullYear() + 1, month, day) || thisYear;
      else candidate = thisYear;
      var back = daysBetween(today, candidate);
      return (back >= -400 && back <= 400) ? candidate : thisYear;
    }

    function findTime(text) {
      var re = /(\d{1,2})\s*:\s*(\d{2})/g, m;
      while ((m = re.exec(text))) {
        var h = Number(m[1]), mi = Number(m[2]);
        var after = text.charAt(m.index + m[0].length);
        if (/\d/.test(after)) continue;
        if (h >= 0 && h <= 23 && mi >= 0 && mi <= 59) return pad2(h) + ':' + pad2(mi);
      }
      return null;
    }

    function findDate(text, today) {
      var m = /(20\d{2})\s*[.\-\/년]\s*(\d{1,2})\s*[.\-\/월]\s*(\d{1,2})\s*일?/.exec(text);
      if (m) return safeDate(Number(m[1]), Number(m[2]), Number(m[3]));

      m = /(\d{1,2})\s*월\s*(\d{1,2})\s*일/.exec(text);
      if (m) return resolveYear(Number(m[1]), Number(m[2]), today);

      var re = /(\d{1,2})\s*[\/.]\s*(\d{1,2})/g;
      while ((m = re.exec(text))) {
        var pre = m.index > 0 ? text.charAt(m.index - 1) : '';
        var post = text.charAt(m.index + m[0].length);
        if (/[\d:.,\/\-]/.test(pre)) continue;
        if (/\d/.test(post)) continue;
        var mo = Number(m[1]), d = Number(m[2]);
        if (mo > 12 && d >= 1 && d <= 12) { var swap = mo; mo = d; d = swap; }
        return resolveYear(mo, d, today);
      }
      return null;
    }

    function findAmount(text) {
      var hits = [], m;

      var reWon = /(\d{1,3}(?:,\d{3})+|\d{4,9})\s*원/g;
      while ((m = reWon.exec(text))) {
        var start = m.index;
        if (start > 0 && /[\d,]/.test(text.charAt(start - 1))) continue;
        var value = Number(m[1].replace(/,/g, ''));
        if (!(value > 0)) continue;
        var score = m[1].indexOf(',') >= 0 ? 2 : 0;
        var after = text.slice(start + m[0].length, start + m[0].length + 14);
        if (/일시불|할부/.test(after)) score += 3;
        var before = text.slice(Math.max(0, start - 8), start);
        if (containsAny(before, BAD_AMOUNT_BEFORE)) score -= 12;
        hits.push({ value: value, text: m[0], start: start, score: score });
      }

      if (!hits.length) {
        var reNear = /(\d{1,3}(?:,\d{3})+|\d{4,9})(?=\s*(?:일시불|할부|승인|결제))/g;
        while ((m = reNear.exec(text))) {
          var v2 = Number(m[1].replace(/,/g, ''));
          if (!(v2 > 0)) continue;
          var before2 = text.slice(Math.max(0, m.index - 8), m.index);
          hits.push({
            value: v2, text: m[0], start: m.index,
            score: containsAny(before2, BAD_AMOUNT_BEFORE) ? -12 : 1
          });
        }
      }

      if (!hits.length) {
        var reComma = /(\d{1,3}(?:,\d{3})+)/g;
        while ((m = reComma.exec(text))) {
          var v3 = Number(m[1].replace(/,/g, ''));
          if (!(v3 > 0)) continue;
          var before3 = text.slice(Math.max(0, m.index - 8), m.index);
          hits.push({
            value: v3, text: m[0], start: m.index,
            score: containsAny(before3, BAD_AMOUNT_BEFORE) ? -12 : 0
          });
        }
      }

      if (!hits.length) return null;
      hits.sort(function (a, b) {
        if (b.score !== a.score) return b.score - a.score;
        return a.start - b.start;
      });
      var best = hits[0];
      return best.score > -10 ? best : null;
    }

    function scorePlace(s) {
      if (s.length < 2 || s.length > 32) return -1;
      for (var i = 0; i < ISSUER_SHORT.length; i++) {
        if (ISSUER_SHORT[i].toLowerCase() === s.toLowerCase()) return -1;
      }
      if (s.indexOf('*') >= 0) return -1;
      if ((s.match(/[가-힣A-Za-z]/g) || []).length < 2) return -1;
      if (/^[\d\s]+$/.test(s)) return -1;
      var score = 0;
      if (/[가-힣]/.test(s)) score += 4;
      if (/[A-Za-z]{2,}/.test(s)) score += 2;
      if (!/\d/.test(s)) score += 2; else score -= 1;
      if (s.length >= 3 && s.length <= 20) score += 1;
      if (!/\d/.test(s) && s === s.toUpperCase() && s.length <= 12) score -= 4;
      return score;
    }

    function findPlace(text, amount, time) {
      var lines = text.split('\n').map(function (l) { return l.trim(); }).filter(function (l) { return l; });
      var dateTexts = [];
      var m;
      m = /(20\d{2})\s*[.\-\/년]\s*(\d{1,2})\s*[.\-\/월]\s*(\d{1,2})\s*일?/.exec(text);
      if (m) dateTexts.push(m[0].trim());
      m = /(\d{1,2})\s*월\s*(\d{1,2})\s*일/.exec(text);
      if (m) dateTexts.push(m[0].trim());
      if (!dateTexts.length) {
        m = /(\d{1,2})\s*[\/.]\s*(\d{1,2})/.exec(text);
        if (m) dateTexts.push(m[0].trim());
      }

      var best = '', bestScore = -1e9;
      for (var i = 0; i < lines.length; i++) {
        var line = lines[i];
        var hadMerchantLabel = /^(?:가맹점|사용처|이용처|상호|가맹점명)\s*[:：]?\s*/.test(line);
        var s = line.replace(/^(?:가맹점|사용처|이용처|상호|가맹점명)\s*[:：]?\s*/, '');
        s = s.replace(/\[[^\]\n]{0,28}\]/g, ' ');
        s = s.replace(/\d[\d*]{1,5}(?:-[\d*]{1,6}){2,4}/g, ' ');
        if (amount) s = replaceAll(s, amount.text, ' ');
        if (time) s = replaceAll(s, time, ' ');
        for (var t = 0; t < dateTexts.length; t++) s = replaceAll(s, dateTexts[t], ' ');
        s = s.replace(/[가-힣A-Za-z]{0,4}\*{1,4}[가-힣A-Za-z]{0,4}님?/g, ' ');
        s = s.replace(/\*{2,}/g, ' ');
        s = s.replace(/\d+\s*개월/g, ' ');
        for (var a = 0; a < ISSUERS.length; a++) s = replaceAll(s, ISSUERS[a], ' ');
        for (var b = 0; b < KEYWORDS.length; b++) s = replaceAll(s, KEYWORDS[b], ' ');
        s = s.replace(/\d{4,}/g, ' ');
        s = s.replace(/[,，]/g, ' ');
        s = s.replace(/\s+/g, ' ');
        s = s.replace(/^[\s:·\-|.\/\[\]()*_><]+/, '').replace(/[\s:·\-|.\/\[\]()*_><]+$/, '');

        var score = scorePlace(s);
        if (score < 0) continue;
        if (hadMerchantLabel) score += 6;
        if (score > bestScore || (score === bestScore && s.length > best.length)) {
          best = s;
          bestScore = score;
        }
      }
      return best;
    }

    function parseSms(raw, todayOverride) {
      var today = todayOverride || todayDate();
      var text = normalizeSms(raw);
      var cancelled = text.indexOf('취소') >= 0;
      var amountHit = findAmount(text);
      var time = findTime(text);
      var warning = [];

      var date = findDate(text, today);
      if (!date) {
        warning.push('날짜를 읽지 못해 오늘 날짜로 등록합니다');
        date = today;
      }

      var place = findPlace(text, amountHit, time);
      if (!place) warning.push('사용처를 읽지 못했습니다 — 직접 입력해 주세요');

      var amount = amountHit ? amountHit.value : 0;
      if (amount <= 0) warning.push('금액을 찾지 못했습니다');

      return {
        ok: amount > 0 && !cancelled,
        cancelled: cancelled,
        amount: amount,
        date: date,
        place: place,
        time: time || '',
        warning: warning.join(' / ')
      };
    }

    function parseResult(raw) {
      var p = parseSms(raw);
      var d = p.date;
      return {
        ok: p.ok,
        cancelled: p.cancelled,
        amount: p.amount,
        date: d ? isoOf(d) : null,
        mmdd: d ? mmddOf(d) : '',
        weekday: d ? weekdayKo(d) : '',
        place: p.place || '',
        time: p.time,
        warning: p.warning,
        today: isoOf(todayDate())
      };
    }

    return {
      appReady: buildState,
      getState: buildState,
      selectTrip: function (id) { selectTrip(id); return buildState(); },
      addTrip: function (name, start, end) { addTrip(name, start, end); return buildState(); },
      updateTrip: function (id, name, start, end) { updateTrip(id, name, start, end); return buildState(); },
      deleteTrip: function (id) { deleteTrip(id); ensureSeed(); return buildState(); },
      addEntry: function (dateKey, place, amount, method, memo, time, photos) {
        addEntry(dateKey, place, amount, method, memo, time, photos);
        return buildState();
      },
      updateEntry: function (id, dateKey, place, amount, method, memo, time, photos) {
        updateEntry(id, dateKey, place, amount, method, memo, time, photos);
        return buildState();
      },
      deleteEntry: function (id) { deleteEntry(id); return buildState(); },
      deleteDoc: function (id) {
        db.docs = db.docs.filter(function (d) { return d.id !== id; });
        save();
        return buildState();
      },
      parseSms: parseResult,
      debugParseSms: parseSms
    };
  })();

  function localCall(name, args) {
    var fn = Local[name];
    if (typeof fn !== 'function') return null;
    try {
      return fn.apply(Local, args || []);
    } catch (e) {
      console.error('local ' + name, e);
      return null;
    }
  }

  // 테스트에서 JS 파서를 직접 확인할 수 있게 열어 둔다 (앱 동작에는 영향 없음)
  window.__tripLocal = Local;

  // ------------------------------------------------------------ 숫자·문자

  function num(n) { return Number(n || 0).toLocaleString('ko-KR'); }

  function won(n) {
    var v = Number(n || 0);
    return (v < 0 ? '-' : '') + Math.abs(v).toLocaleString('ko-KR') + '원';
  }

  function esc(s) {
    return String(s == null ? '' : s)
      .replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;')
      .replace(/"/g, '&quot;').replace(/'/g, '&#39;');
  }

  function digits(s) { return String(s || '').replace(/[^\d]/g, ''); }

  function toast(msg) {
    toastEl.textContent = msg;
    toastEl.hidden = false;
    clearTimeout(toastTimer);
    toastTimer = setTimeout(function () { toastEl.hidden = true; }, 2200);
  }

  // ------------------------------------------------------------ 요약 카드

  function phaseChipHtml() {
    var s = state;
    if (s.phase === 'ongoing') {
      return '<span class="phase-chip">' + s.dayNo + '일차 / ' + s.trip.dayCount + '일</span>';
    }
    if (s.phase === 'past') return '<span class="phase-chip past">지난 여행</span>';
    return '<span class="phase-chip upcoming">여행 전</span>';
  }

  function totalSubHtml() {
    var s = state;
    if (s.count === 0) {
      return s.phase === 'upcoming'
        ? '출발하면 쓴 만큼 여기에 더해집니다'
        : '아직 기록이 없습니다 — 문자나 직접 입력으로 더해 보세요';
    }
    var parts = [];
    if (s.phase === 'ongoing') parts.push('오늘 ' + won(s.todaySpent));
    parts.push('하루 평균 ' + won(s.perDay));
    return parts.join(' · ');
  }

  function summaryHtml() {
    if (!state.trip) return noTripHtml();
    var s = state;
    var tripIndex = -1;
    for (var i = 0; i < s.trips.length; i++) if (s.trips[i].selected) tripIndex = i;
    var prevOff = tripIndex <= 0;
    var nextOff = tripIndex < 0 || tripIndex >= s.trips.length - 1;

    return '' +
      '<section class="card summary">' +
        '<div class="trip-nav">' +
          '<button class="nav-btn" data-act="prevTrip" aria-label="이전 여행"' + (prevOff ? ' disabled' : '') + '>‹</button>' +
          '<button class="trip-center" data-act="tripList">' +
            '<div class="trip-name">' + esc(s.trip.name) + '</div>' +
            '<div class="trip-range">' + esc(s.trip.period) + '</div>' +
            phaseChipHtml() +
          '</button>' +
          '<button class="nav-btn" data-act="nextTrip" aria-label="다음 여행"' + (nextOff ? ' disabled' : '') + '>›</button>' +
        '</div>' +

        '<div class="total-block">' +
          '<div class="total-label">총 지출</div>' +
          '<div class="total-amount">' + num(s.total) + '<span class="won">원</span></div>' +
          '<div class="total-sub">' + esc(totalSubHtml()) + '</div>' +
        '</div>' +

        '<div class="cells">' +
          '<div class="cell card-cell">' +
            '<div class="cell-label">💳 카드</div>' +
            '<div class="cell-value">' + won(s.card) + '</div>' +
          '</div>' +
          '<div class="cell cash-cell">' +
            '<div class="cell-label">💵 현금</div>' +
            '<div class="cell-value">' + won(s.cash) + '</div>' +
          '</div>' +
          '<div class="cell">' +
            '<div class="cell-label">건수</div>' +
            '<div class="cell-value">' + s.count + '건</div>' +
          '</div>' +
        '</div>' +

        '<div class="sum-btns">' +
          '<button class="ghost-btn" data-act="tripList">여행 바꾸기</button>' +
          '<button class="ghost-btn" data-act="tripForm" data-mode="edit">여행 정보</button>' +
        '</div>' +
      '</section>';
  }

  function noTripHtml() {
    return '' +
      '<section class="card empty">' +
        '<div class="empty-ico">✈️</div>' +
        '<div class="empty-title">여행을 먼저 만들까요?</div>' +
        '<div class="empty-desc">여행 이름과 기간을 정하면<br>그 여행의 지출만 따로 모입니다.</div>' +
        '<div class="row-btns"><button class="solid-btn" data-act="tripForm" data-mode="new">＋ 새 여행 만들기</button></div>' +
      '</section>';
  }

  // ------------------------------------------------------------ 날짜별 내역

  function entryPhotosHtml(e) {
    if (!e.photos || !e.photos.length) return '';
    var thumbs = e.photos.map(function (p, i) {
      return '<button class="thumb" data-act="viewPhoto" data-id="' + esc(e.id) + '" data-i="' + i + '">' +
        (p.thumb ? '<img src="' + esc(p.thumb) + '" alt="첨부 사진" data-photo="' + esc(p.name) + '" data-thumb="1">' : '') +
        '</button>';
    }).join('');
    return '<div class="entry-photos">' + thumbs + '</div>';
  }

  function entryHtml(e) {
    var meta = [];
    if (e.place) meta.push(e.memo);
    else if (e.memo) meta.push(e.memo);
    if (e.time) meta.push(e.time);
    var memoText = meta.filter(function (x) { return !!x; }).join(' · ');
    return '' +
      '<div class="entry-block">' +
        '<button class="entry" data-act="edit" data-id="' + esc(e.id) + '">' +
          '<span class="mb ' + esc(e.method) + '">' + esc(e.methodLabel) + '</span>' +
          '<span class="entry-main">' +
            '<span class="entry-place' + (e.place ? '' : ' blank') + '">' + (e.place ? esc(e.place) : '사용처 없음') + '</span>' +
            '<span class="entry-meta">' + esc(memoText) + '</span>' +
          '</span>' +
          '<span class="entry-amount">' + won(e.amount) + '</span>' +
        '</button>' +
        entryPhotosHtml(e) +
      '</div>';
  }

  function dayHtml(d) {
    var noHtml = d.dayNo > 0
      ? '<span class="day-no">' + d.dayNo + '일차</span>'
      : '<span class="day-no outside">기간 밖</span>';
    return '' +
      '<section class="card day">' +
        '<div class="day-head">' +
          noHtml +
          '<span class="day-date">' + esc(d.mmdd) + ' (' + esc(d.weekday) + ')</span>' +
          (d.isToday ? '<span class="today-chip">오늘</span>' : '') +
          '<span class="day-sub">' + won(d.total) + '</span>' +
          '<button class="add-mini" data-act="add" data-date="' + esc(d.date) + '" aria-label="이 날 내역 추가">+</button>' +
        '</div>' +
        '<div class="entries">' + d.entries.map(entryHtml).join('') + '</div>' +
      '</section>';
  }

  function docsHtml() {
    var docs = state.docs || [];
    var rows = docs.map(function (d) {
      var meta = [];
      if (d.added) meta.push(d.added);
      if (d.sizeLabel) meta.push(d.sizeLabel);
      return '' +
        '<div class="doc" data-act="openDoc" data-id="' + esc(d.id) + '">' +
          '<span class="doc-ico">📄</span>' +
          '<span class="doc-main">' +
            '<span class="doc-name">' + esc(d.name) + '</span>' +
            '<span class="doc-meta">' + esc(meta.join(' · ')) + '</span>' +
          '</span>' +
          '<span class="doc-open">열기</span>' +
          '<button class="doc-del" data-act="askDeleteDoc" data-id="' + esc(d.id) + '" aria-label="문서 삭제">✕</button>' +
        '</div>';
    }).join('');

    return '' +
      '<section class="card docs">' +
        '<div class="docs-head">' +
          '<div class="docs-title">📄 일정표 · 문서 보관</div>' +
          '<button class="doc-add" data-act="addDoc">＋ PDF</button>' +
        '</div>' +
        (docs.length
          ? '<div class="doc-list">' + rows + '</div>'
          : '<div class="docs-empty">일정표·항공권·숙소 예약증 PDF를 넣어 두면 여행 중에 바로 열어볼 수 있어요.</div>') +
      '</section>';
  }

  function backupHtml() {
    return '' +
      '<section class="card tools">' +
        '<button class="tool-btn" data-act="backupSheet">' +
          '<span class="tool-ico">📦</span>' +
          '<span class="tool-main">' +
            '<span class="tool-title">백업 · 복원</span>' +
            '<span class="tool-sub">지출·사진·PDF를 zip 하나로</span>' +
          '</span>' +
          '<span class="tool-arrow">›</span>' +
        '</button>' +
      '</section>';
  }

  function pdfToolHtml() {
    if (!state.trip) return '';
    return '' +
      '<section class="card tools">' +
        '<button class="tool-btn" data-act="pdfSheet">' +
          '<span class="tool-ico">📄</span>' +
          '<span class="tool-main">' +
            '<span class="tool-title">PDF로 내보내기</span>' +
            '<span class="tool-sub">기간 전체 · 하루만 골라 A4 정산 표</span>' +
          '</span>' +
          '<span class="tool-arrow">›</span>' +
        '</button>' +
      '</section>';
  }

  function daysHtml() {
    var s = state;
    if (!s.trip) return '';
    if (!s.days.length) {
      return '' +
        '<section class="card empty">' +
          '<div class="empty-ico">🧾</div>' +
          '<div class="empty-title">아직 기록이 없어요</div>' +
          '<div class="empty-desc">카드 승인 문자를 붙여넣거나<br>직접 입력하면 쓴 만큼 더해집니다.</div>' +
          '<div class="row-btns">' +
            '<button class="solid-btn" data-act="sms">✉️ 문자로 추가</button>' +
          '</div>' +
        '</section>';
    }
    return '' +
      '<div class="section-head">' +
        '<div class="section-title">일자별 내역</div>' +
        '<div class="section-meta">' + s.count + '건 · ' + won(s.total) + '</div>' +
      '</div>' +
      s.days.map(dayHtml).join('');
  }

  function modeNoteHtml() {
    if (MODE !== 'local') return '';
    var detail = bridgeError ? ' (' + bridgeError.slice(0, 60) + ')' : '';
    return '<div class="mode-note" title="' + esc(bridgeError) + '">' +
      '기기 저장 모드 — 앱 연결이 없어 이 브라우저에만 기록합니다' + esc(detail) + '</div>';
  }

  function render() {
    if (!state) return;
    var y = window.scrollY;
    appEl.innerHTML = modeNoteHtml() + summaryHtml() + daysHtml() +
      (state.trip ? pdfToolHtml() + docsHtml() + backupHtml() : '');
    window.scrollTo(0, y);
    attachPhotoFallbacks(appEl);
  }

  // ------------------------------------------------------------ 시트 공통

  function openSheet(inner) {
    sheetRoot.innerHTML = '<div class="overlay"><div class="sheet">' + inner + '</div></div>';
    var first = sheetRoot.querySelector('input, textarea');
    if (first && first.type !== 'date') {
      try { first.focus(); } catch (e) { /* ignore */ }
    }
    attachPhotoFallbacks(sheetRoot);
  }

  function closeSheet() {
    if (!sheetSaved) discardUnsavedPhotos();
    sheetRoot.innerHTML = '';
    sheetPhotos = [];
    sheetOriginal = [];
    sheetSaved = false;
  }

  function sheetOpen() { return !!sheetRoot.firstChild; }

  /** 저장하지 않고 닫은 시트에 새로 붙인 사진 파일은 앱 저장소에서도 지운다. */
  function discardUnsavedPhotos() {
    var extra = sheetPhotos.filter(function (p) {
      return sheetOriginal.indexOf(p.name) < 0;
    }).map(function (p) { return p.name; });
    if (!extra.length) return;
    try { callBridge('discardPhotos', [extra.join(';')]); } catch (e) { /* 무시 */ }
  }

  function findEntry(id) {
    if (!state) return null;
    var days = state.days || [];
    for (var i = 0; i < days.length; i++) {
      for (var j = 0; j < days[i].entries.length; j++) {
        if (days[i].entries[j].id === id) return days[i].entries[j];
      }
    }
    return null;
  }

  function bindAmountInput(id) {
    var input = document.getElementById(id);
    if (!input) return;
    input.addEventListener('input', function () {
      var v = digits(input.value);
      input.value = v ? Number(v).toLocaleString('ko-KR') : '';
    });
  }

  function segHtml(method) {
    return '' +
      '<div class="seg" id="fMethod">' +
        '<button class="seg-btn' + (method !== 'cash' ? ' active' : '') + '" data-act="pickMethod" data-m="card">💳 카드</button>' +
        '<button class="seg-btn' + (method === 'cash' ? ' active' : '') + '" data-act="pickMethod" data-m="cash">💵 현금</button>' +
      '</div>';
  }

  function activeMethod() {
    var el = sheetRoot.querySelector('.seg-btn.active');
    return el ? el.getAttribute('data-m') : 'card';
  }

  function pickMethod(btn) {
    var all = sheetRoot.querySelectorAll('.seg-btn');
    for (var i = 0; i < all.length; i++) all[i].classList.remove('active');
    btn.classList.add('active');
  }

  function defaultDate() {
    if (!state || !state.trip) return state ? state.today : isoOf(todayDate());
    var t = state.today, trip = state.trip;
    if (t < trip.start) return trip.start;
    if (t > trip.end) return trip.end;
    return t;
  }

  // ------------------------------------------------------------ 사진 첨부 UI

  function photoStripHtml() {
    var thumbs = sheetPhotos.map(function (p, i) {
      return '<span class="pthumb">' +
        (p.thumb ? '<img src="' + esc(p.thumb) + '" alt="첨부 사진" data-photo="' + esc(p.name) + '" data-thumb="1">' : '') +
        '<button class="pthumb-del" data-act="removePhoto" data-i="' + i + '" aria-label="사진 빼기">✕</button>' +
        '</span>';
    }).join('');
    return '<span class="pstrip" id="photoStrip">' + thumbs +
      '<button class="padd" data-act="addPhotos" aria-label="사진 첨부">📷<span>사진</span></button>' +
      '</span>';
  }

  function renderPhotoStrip() {
    var strip = document.getElementById('photoStrip');
    if (!strip) return;
    var wrap = strip.parentNode;
    wrap.innerHTML = photoStripHtml();
    attachPhotoFallbacks(wrap);
  }

  function addPhotosRequest() {
    if (!isBridge()) {
      toast('사진 첨부는 앱에서 사용할 수 있습니다');
      return;
    }
    try {
      window.TripBridge.addPhotos();
      toast('사진을 고르는 중…');
    } catch (e) {
      toast('사진을 열지 못했습니다');
    }
  }

  function isBridge() {
    return MODE === 'bridge' && window.TripBridge && typeof window.TripBridge.addPhotos === 'function';
  }

  function removePhoto(index) {
    var photo = sheetPhotos[index];
    if (!photo) return;
    sheetPhotos.splice(index, 1);
    if (sheetOriginal.indexOf(photo.name) < 0) {
      try { callBridge('discardPhotos', [photo.name]); } catch (e) { /* 무시 */ }
    }
    renderPhotoStrip();
  }

  /**
   * 사진이 화면에 뜨지 않으면(기기가 file:// 사진을 막는 경우 등) 앱 다리에서
   * data URL 로 받아 한 번 더 시도한다. 그래도 안 되면 썸네일 자리에 카메라 표시가 남는다.
   */
  function attachPhotoFallbacks(root) {
    var scope = root || document;
    var imgs = scope.querySelectorAll('img[data-photo]');
    for (var i = 0; i < imgs.length; i++) {
      (function (img) {
        function giveUp() {
          img.classList.add('fail');
          var stage = img.closest ? img.closest('.viewer-stage') : null;
          if (stage) stage.classList.add('broken');
        }
        function retry() {
          if (img.getAttribute('data-tried') === '1') { giveUp(); return; }
          img.setAttribute('data-tried', '1');
          var data = '';
          try {
            data = window.TripBridge && window.TripBridge.imageData
              ? window.TripBridge.imageData(img.getAttribute('data-photo'), img.getAttribute('data-thumb') === '1')
              : '';
          } catch (e) { data = ''; }
          if (data) img.src = data; else giveUp();
        }
        img.addEventListener('error', retry);
        img.addEventListener('load', function () {
          var stage = img.closest ? img.closest('.viewer-stage') : null;
          if (stage) stage.classList.remove('broken');
        });
        // 이미 실패한 채로 그려진 경우(캐시된 실패)도 한 번 더 시도한다
        if (img.complete && img.naturalWidth === 0 && !img.getAttribute('data-tried')) retry();
      })(imgs[i]);
    }
  }

  // ------------------------------------------------------------ 사진 크게 보기

  function openViewer(photos, index, caption) {
    if (!photos || !photos.length) return;
    viewer = {
      photos: photos,
      index: Math.max(0, Math.min(index || 0, photos.length - 1)),
      scale: 1,
      x: 0,
      y: 0,
      caption: caption || ''
    };
    renderViewer();
  }

  function closeViewer() {
    viewer = null;
    viewerRoot.innerHTML = '';
  }

  function viewerNav(delta) {
    if (!viewer) return;
    var next = viewer.index + delta;
    if (next < 0 || next >= viewer.photos.length) return;
    viewer.index = next;
    viewer.scale = 1;
    viewer.x = 0;
    viewer.y = 0;
    renderViewer();
  }

  function viewerSetScale(scale, x, y) {
    if (!viewer) return;
    viewer.scale = Math.max(1, Math.min(5, scale));
    viewer.x = viewer.scale === 1 ? 0 : (x || 0);
    viewer.y = viewer.scale === 1 ? 0 : (y || 0);
    var img = viewerRoot.querySelector('.viewer-img');
    if (img) {
      img.style.transform = 'translate(' + viewer.x + 'px,' + viewer.y + 'px) scale(' + viewer.scale + ')';
    }
    var label = viewerRoot.querySelector('.viewer-zoom-label');
    if (label) label.textContent = viewer.scale === 1 ? '확대' : Math.round(viewer.scale * 100) + '%';
  }

  function viewerToggleZoom() {
    if (!viewer) return;
    viewerSetScale(viewer.scale === 1 ? 2.5 : 1, 0, 0);
  }

  function renderViewer() {
    if (!viewer) { viewerRoot.innerHTML = ''; return; }
    var p = viewer.photos[viewer.index];
    var multi = viewer.photos.length > 1;
    viewerRoot.innerHTML = '' +
      '<div class="viewer" id="viewer">' +
        '<div class="viewer-bar">' +
          '<button class="viewer-btn" data-act="closeViewer" aria-label="닫기">✕</button>' +
          '<span class="viewer-count">' + (viewer.index + 1) + ' / ' + viewer.photos.length + '</span>' +
          '<button class="viewer-btn small" data-act="toggleZoom"><span class="viewer-zoom-label">' +
            (viewer.scale === 1 ? '확대' : Math.round(viewer.scale * 100) + '%') + '</span></button>' +
        '</div>' +
        '<div class="viewer-stage" id="viewerStage">' +
          '<img class="viewer-img" src="' + esc(p.url || p.thumb || '') + '" alt="첨부 사진 크게 보기" ' +
            'data-photo="' + esc(p.name) + '" data-thumb="0" ' +
            'style="transform:translate(0px,0px) scale(1)">' +
          '<div class="viewer-missing">사진을 불러오지 못했습니다</div>' +
        '</div>' +
        (multi
          ? '<button class="viewer-arrow left" data-act="viewerPrev" aria-label="이전 사진">‹</button>' +
            '<button class="viewer-arrow right" data-act="viewerNext" aria-label="다음 사진">›</button>'
          : '') +
        (viewer.caption ? '<div class="viewer-caption">' + esc(viewer.caption) + '</div>' : '') +
      '</div>';

    attachPhotoFallbacks(viewerRoot);
    var stage = document.getElementById('viewerStage');
    if (stage) bindViewerGestures(stage);
  }

  /** 두 손가락 확대·끌어서 이동·두 번 눌러 확대. */
  function bindViewerGestures(stage) {
    var pointers = {};
    var start = null;

    stage.addEventListener('pointerdown', function (ev) {
      if (!ev.isPrimary && Object.keys(pointers).length >= 2) return;
      pointers[ev.pointerId] = { x: ev.clientX, y: ev.clientY };
      var ids = Object.keys(pointers);
      if (ids.length === 2) {
        var a = pointers[ids[0]], b = pointers[ids[1]];
        start = {
          dist: Math.hypot(a.x - b.x, a.y - b.y) || 1,
          scale: viewer ? viewer.scale : 1
        };
      } else if (ids.length === 1) {
        start = { x: ev.clientX, y: ev.clientY, ox: viewer ? viewer.x : 0, oy: viewer ? viewer.y : 0 };
      }
    });

    stage.addEventListener('pointermove', function (ev) {
      if (!pointers[ev.pointerId] || !viewer) return;
      pointers[ev.pointerId] = { x: ev.clientX, y: ev.clientY };
      var ids = Object.keys(pointers);
      if (ids.length >= 2 && start && start.dist) {
        var a = pointers[ids[0]], b = pointers[ids[1]];
        var dist = Math.hypot(a.x - b.x, a.y - b.y) || 1;
        viewerSetScale(start.scale * (dist / start.dist), viewer.x, viewer.y);
      } else if (ids.length === 1 && start && viewer.scale > 1) {
        var dx = ev.clientX - start.x, dy = ev.clientY - start.y;
        viewerSetScale(viewer.scale, start.ox + dx, start.oy + dy);
      }
    });

    function end(ev) {
      delete pointers[ev.pointerId];
      start = null;
    }
    stage.addEventListener('pointerup', end);
    stage.addEventListener('pointercancel', end);

    stage.addEventListener('dblclick', function () { viewerToggleZoom(); });
  }

  // ------------------------------------------------------------ 직접 입력·수정

  function manualSheet() {
    if (!state) { toast('잠시 후 다시 눌러 주세요'); return; }
    if (!state.trip) { tripFormSheet('new'); return; }
    entrySheet(null, defaultDate(), '직접 입력');
  }

  function entrySheet(entry, dateKey, titleOverride) {
    if (!state || !state.trip) { toast('여행을 먼저 만들어 주세요'); return; }
    var editing = !!entry;
    var method = editing ? entry.method : 'card';
    var amount = editing ? entry.amount : 0;
    var date = editing ? entry.date : (dateKey || defaultDate());

    sheetPhotos = (editing && entry.photos ? entry.photos.slice() : []);
    sheetOriginal = sheetPhotos.map(function (p) { return p.name; });
    sheetSaved = false;

    openSheet('' +
      '<div class="sheet-grip"></div>' +
      '<div class="sheet-title">' + esc(titleOverride || (editing ? '내역 수정' : '내역 추가')) + '</div>' +
      '<div class="sheet-desc">' + (editing
        ? '금액·사용처·결제수단을 고쳐 저장하세요.'
        : '쓴 금액을 더합니다. 사진을 붙이면 영수증도 함께 남습니다.') + '</div>' +

      '<div class="field"><div class="field-label">금액</div>' +
        '<input id="fAmount" class="input amount-input" inputmode="numeric" value="' +
        (amount ? num(amount) : '') + '" placeholder="0"></div>' +

      '<div class="field"><div class="field-label">사용처</div>' +
        '<input id="fPlace" class="input" value="' + esc(editing ? entry.place : '') +
        '" placeholder="예: 공항 주차비, 고등어횟집"></div>' +

      '<div class="field"><div class="field-label">결제수단</div>' + segHtml(method) + '</div>' +

      '<div class="field"><div class="field-label">📷 사진 (영수증 · 여행 사진)</div>' +
        '<div class="pstrip-wrap">' + photoStripHtml() + '</div>' +
      '</div>' +

      '<div class="field"><div class="field-label">날짜</div>' +
        '<input id="fDate" class="input" type="date" value="' + esc(date) + '"></div>' +

      '<div class="field"><div class="field-label">메모 (선택)</div>' +
        '<input id="fMemo" class="input" value="' + esc(editing ? entry.memo : '') +
        '" placeholder="예: 렌터카 주유"></div>' +

      '<div class="sheet-btns">' +
        '<button class="solid-btn" data-act="saveEntry"' +
          (editing ? ' data-id="' + esc(entry.id) + '" data-time="' + esc(entry.time || '') + '"' : '') + '>' +
          (editing ? '저장' : '추가') + '</button>' +
        (editing ? '<button class="ghost-btn danger" data-act="askDeleteEntry" data-id="' + esc(entry.id) + '">삭제</button>' : '') +
        '<button class="ghost-btn" data-act="closeSheet">취소</button>' +
      '</div>');

    bindAmountInput('fAmount');
  }

  function saveEntry(btn) {
    var amount = Number(digits(document.getElementById('fAmount').value));
    var place = document.getElementById('fPlace').value.trim();
    var date = document.getElementById('fDate').value;
    var memo = document.getElementById('fMemo').value.trim();
    if (!amount) { toast('금액을 입력해 주세요'); return; }
    if (!date) { toast('날짜를 골라 주세요'); return; }
    var method = activeMethod();
    var id = btn.getAttribute('data-id');
    var photos = photosCsv(sheetPhotos);
    var view = id
      ? call('updateEntry', [id, date, place, amount, method, memo, btn.getAttribute('data-time') || '', photos])
      : call('addEntry', [date, place, amount, method, memo, '', photos]);
    if (view) {
      sheetSaved = true;
      applyState(view);
      closeSheet();
      toast((id ? '수정했습니다' : '추가했습니다') + ' · 총 ' + won(view.total));
    } else {
      toast('저장하지 못했습니다');
    }
  }

  function askDeleteEntry(id) {
    openSheet('' +
      '<div class="sheet-grip"></div>' +
      '<div class="sheet-title">이 내역을 지울까요?</div>' +
      '<div class="sheet-desc">지운 내역은 되돌릴 수 없습니다. 붙인 사진도 함께 지워집니다.</div>' +
      '<div class="sheet-btns">' +
        '<button class="solid-btn danger" data-act="doDeleteEntry" data-id="' + esc(id) + '">삭제</button>' +
        '<button class="ghost-btn" data-act="closeSheet">취소</button>' +
      '</div>');
  }

  // ------------------------------------------------------------ 문자로 추가

  function smsSheet(text) {
    sheetPhotos = [];
    sheetOriginal = [];
    sheetSaved = false;
    openSheet('' +
      '<div class="sheet-grip"></div>' +
      '<div class="sheet-title">카드 승인 문자로 추가</div>' +
      '<div class="sheet-desc">승인 문자를 그대로 붙여넣으면 날짜·사용처·금액을 자동으로 읽어 <b>카드</b>로 더합니다.</div>' +
      '<textarea id="smsText" class="sms-area" placeholder="[Web발신]&#10;신한카드 1234 승인&#10;김*수님&#10;11/30 14:10&#10;12,000원 일시불&#10;제주공항 주차장">' +
        esc(text || '') + '</textarea>' +
      '<div class="row-btns">' +
        '<button class="ghost-btn" data-act="paste">📋 붙여넣기</button>' +
        '<button class="ghost-btn" data-act="clearSms">지우기</button>' +
      '</div>' +
      '<div class="sheet-btns"><button class="solid-btn" data-act="analyze">문자 분석</button></div>');
  }

  function analyzeSms() {
    var area = document.getElementById('smsText');
    var text = area ? area.value.trim() : '';
    if (!text) { toast('문자를 붙여넣어 주세요'); return; }
    var r = call('parseSms', [text]);
    if (!r) { toast('분석할 수 없습니다'); return; }
    lastSms = text;
    parsedSheet(r);
  }

  function parsedSheet(r) {
    if (!state || !state.trip) { toast('여행을 먼저 만들어 주세요'); return; }
    var disabled = r.cancelled || r.amount <= 0;

    sheetPhotos = [];
    sheetOriginal = [];
    sheetSaved = false;

    var warn = r.warning
      ? '<div class="warn' + (r.cancelled ? ' bad' : '') + '">' + esc(r.warning) + '</div>'
      : '';
    var cancelWarn = r.cancelled
      ? '<div class="warn bad">취소 문자입니다. 등록하지 않습니다.</div>'
      : '';
    var outsideWarn = '';
    if (r.date && (r.date < state.trip.start || r.date > state.trip.end)) {
      outsideWarn = '<div class="warn">여행 기간(' + esc(state.trip.period) + ') 밖 날짜입니다. 그대로 등록하면 \'기간 밖\'으로 모입니다.</div>';
    }

    openSheet('' +
      '<div class="sheet-grip"></div>' +
      '<div class="sheet-title">이렇게 더할까요?</div>' +
      '<div class="result-card">' +
        '<div class="result-top">' +
          '<span class="result-amount">' + won(r.amount) + '</span>' +
          (r.date ? '<span class="pill neutral">' + esc(r.mmdd) + ' (' + esc(r.weekday) + ')' +
            (r.time ? ' ' + esc(r.time) : '') + '</span>' : '') +
        '</div>' +
        '<div class="result-place">' + (r.place ? esc(r.place) : '사용처를 직접 입력해 주세요') + '</div>' +
      '</div>' +
      cancelWarn + warn + outsideWarn +
      '<div class="field"><div class="field-label">사용처</div>' +
        '<input id="pPlace" class="input" value="' + esc(r.place) + '" placeholder="예: 제주공항 주차장"></div>' +
      '<div class="field-2">' +
        '<div class="field"><div class="field-label">금액</div>' +
          '<input id="pAmount" class="input amount-input" inputmode="numeric" value="' + num(r.amount) + '"></div>' +
        '<div class="field"><div class="field-label">날짜</div>' +
          '<input id="pDate" class="input" type="date" value="' + esc(r.date || defaultDate()) + '"></div>' +
      '</div>' +
      '<div class="field"><div class="field-label">결제수단</div>' + segHtml('card') + '</div>' +
      '<div class="field"><div class="field-label">📷 영수증 사진 (선택)</div>' +
        '<div class="pstrip-wrap">' + photoStripHtml() + '</div>' +
      '</div>' +
      '<div class="field"><div class="field-label">메모 (선택)</div>' +
        '<input id="pMemo" class="input" placeholder="비워 두어도 됩니다"></div>' +
      '<div class="sheet-btns">' +
        (disabled
          ? '<button class="ghost-btn" data-act="backToSms">다시 붙여넣기</button>'
          : '<button class="solid-btn" data-act="register" data-time="' + esc(r.time) + '">추가</button>' +
            '<button class="ghost-btn" data-act="backToSms">다시 붙여넣기</button>') +
      '</div>');

    bindAmountInput('pAmount');
  }

  function registerParsed(btn) {
    var place = document.getElementById('pPlace').value.trim();
    var amount = Number(digits(document.getElementById('pAmount').value));
    var date = document.getElementById('pDate').value;
    var memo = document.getElementById('pMemo').value.trim();
    if (!amount) { toast('금액을 입력해 주세요'); return; }
    if (!date) { toast('날짜를 골라 주세요'); return; }
    var view = call('addEntry', [
      date, place, amount, activeMethod(), memo, btn.getAttribute('data-time') || '', photosCsv(sheetPhotos)
    ]);
    if (view) {
      sheetSaved = true;
      applyState(view);
      closeSheet();
      toast('추가했습니다 · 총 ' + won(view.total));
    } else {
      toast('추가하지 못했습니다');
    }
  }

  // ------------------------------------------------------------ 여행 관리

  function tripListSheet() {
    if (!state) return;
    var s = state;
    var items = s.trips.map(function (t) {
      return '' +
        '<button class="trip-item' + (t.selected ? ' selected' : '') + '" data-act="pickTrip" data-id="' + esc(t.id) + '">' +
          '<span class="ti-main">' +
            '<span class="ti-name">' + esc(t.name) + '</span>' +
            '<span class="ti-period">' + esc(t.period) + ' · ' + t.count + '건</span>' +
          '</span>' +
          '<span class="ti-total">' + won(t.total) + '</span>' +
          '<span class="ti-check">' + (t.selected ? '✓' : '') + '</span>' +
        '</button>';
    }).join('');

    openSheet('' +
      '<div class="sheet-grip"></div>' +
      '<div class="sheet-title">여행 선택</div>' +
      '<div class="sheet-desc">여행마다 지출을 따로 모읍니다. 눌러서 바꿔 보세요.</div>' +
      '<div class="trip-list">' + items + '</div>' +
      (s.trip
        ? '<div class="row-btns">' +
            '<button class="ghost-btn" data-act="tripForm" data-mode="edit">이름·기간 수정</button>' +
            '<button class="ghost-btn danger" data-act="askDeleteTrip" data-id="' + esc(s.trip.id) + '">이 여행 삭제</button>' +
          '</div>'
        : '') +
      '<div class="sheet-btns"><button class="solid-btn" data-act="tripForm" data-mode="new">＋ 새 여행</button></div>');
  }

  function tripFormSheet(mode) {
    var editing = mode === 'edit' && state && state.trip;
    var trip = editing ? state.trip : null;
    var today = state ? state.today : isoOf(todayDate());
    var start = trip ? trip.start : today;
    var end = trip ? trip.end : isoOf(addDays(parseIso(today) || todayDate(), 2));

    openSheet('' +
      '<div class="sheet-grip"></div>' +
      '<div class="sheet-title">' + (editing ? '여행 정보 수정' : '새 여행') + '</div>' +
      '<div class="sheet-desc">이름과 기간은 나중에 언제든 바꿀 수 있습니다.</div>' +
      '<div class="field"><div class="field-label">여행 이름</div>' +
        '<input id="tName" class="input" value="' + esc(trip ? trip.name : '') + '" placeholder="예: 제주여행"></div>' +
      '<div class="field-2">' +
        '<div class="field"><div class="field-label">시작일</div>' +
          '<input id="tStart" class="input" type="date" value="' + esc(start) + '"></div>' +
        '<div class="field"><div class="field-label">종료일</div>' +
          '<input id="tEnd" class="input" type="date" value="' + esc(end) + '"></div>' +
      '</div>' +
      '<div class="sheet-btns">' +
        '<button class="solid-btn" data-act="saveTrip" data-mode="' + (editing ? 'edit' : 'new') + '"' +
          (editing ? ' data-id="' + esc(trip.id) + '"' : '') + '>' + (editing ? '저장' : '만들기') + '</button>' +
        '<button class="ghost-btn" data-act="closeSheet">취소</button>' +
      '</div>');
  }

  function saveTrip(btn) {
    var name = document.getElementById('tName').value.trim();
    var start = document.getElementById('tStart').value;
    var end = document.getElementById('tEnd').value;
    if (!start || !end) { toast('기간을 골라 주세요'); return; }
    var id = btn.getAttribute('data-id');
    var view = id
      ? call('updateTrip', [id, name, start, end])
      : call('addTrip', [name, start, end]);
    if (view) {
      applyState(view);
      closeSheet();
      toast(id ? '여행 정보를 고쳤습니다' : '여행을 만들었습니다');
    } else {
      toast('저장하지 못했습니다');
    }
  }

  function askDeleteTrip(id) {
    var count = state ? state.count : 0;
    var docs = state ? (state.docs || []).length : 0;
    openSheet('' +
      '<div class="sheet-grip"></div>' +
      '<div class="sheet-title">이 여행을 지울까요?</div>' +
      '<div class="sheet-desc">이 여행의 지출 ' + count + '건과 문서 ' + docs + '개가 함께 지워집니다. 되돌릴 수 없습니다.</div>' +
      '<div class="sheet-btns">' +
        '<button class="solid-btn danger" data-act="doDeleteTrip" data-id="' + esc(id) + '">여행 삭제</button>' +
        '<button class="ghost-btn" data-act="closeSheet">취소</button>' +
      '</div>');
  }

  function shiftTrip(delta) {
    if (!state || !state.trips.length) return;
    var idx = 0;
    for (var i = 0; i < state.trips.length; i++) if (state.trips[i].selected) idx = i;
    var next = idx + delta;
    if (next < 0 || next >= state.trips.length) return;
    var view = call('selectTrip', [state.trips[next].id]);
    if (view) applyState(view);
  }

  // ------------------------------------------------------------ 문서(PDF)

  function addDocRequest() {
    if (!isBridge()) {
      toast('PDF 보관은 앱에서 사용할 수 있습니다');
      return;
    }
    try {
      window.TripBridge.addDoc();
      toast('PDF를 고르는 중…');
    } catch (e) {
      toast('파일을 열지 못했습니다');
    }
  }

  function openDocRequest(id) {
    if (!isBridge()) {
      toast('앱에서 PDF를 열 수 있습니다');
      return;
    }
    try {
      window.TripBridge.openDoc(id);
    } catch (e) {
      toast('PDF를 열지 못했습니다');
    }
  }

  function askDeleteDoc(id) {
    var doc = null;
    (state.docs || []).forEach(function (d) { if (d.id === id) doc = d; });
    openSheet('' +
      '<div class="sheet-grip"></div>' +
      '<div class="sheet-title">이 문서를 지울까요?</div>' +
      '<div class="sheet-desc">' + esc(doc ? doc.name : '문서') + '<br>보관함에서 지우면 되돌릴 수 없습니다.</div>' +
      '<div class="sheet-btns">' +
        '<button class="solid-btn danger" data-act="doDeleteDoc" data-id="' + esc(id) + '">문서 삭제</button>' +
        '<button class="ghost-btn" data-act="closeSheet">취소</button>' +
      '</div>');
  }

  // ------------------------------------------------------------ 백업·복원

  function backupSheet() {
    openSheet('' +
      '<div class="sheet-grip"></div>' +
      '<div class="sheet-title">백업 · 복원</div>' +
      '<div class="sheet-desc">지출 내역(data.json·summary.csv)과 영수증·여행 사진, 보관한 PDF를 ' +
        '<b>zip 파일 하나</b>로 묶습니다. 새 폰에서 이 파일 하나만 복원하면 그대로 돌아옵니다.</div>' +
      '<div class="sheet-btns">' +
        '<button class="solid-btn" data-act="makeBackup" data-all="0">이 여행만 백업</button>' +
        '<button class="ghost-btn" data-act="makeBackup" data-all="1">전체 여행 백업</button>' +
        '<button class="ghost-btn" data-act="restoreBackup">📥 백업 파일 복원</button>' +
        '<button class="ghost-btn" data-act="closeSheet">닫기</button>' +
      '</div>');
  }

  function makeBackup(all) {
    if (!isBridge()) {
      toast('백업은 앱에서 만들 수 있습니다');
      return;
    }
    toast('백업 파일을 만드는 중…');
    var result = null;
    try {
      result = JSON.parse(window.TripBridge.createBackup(!!all));
    } catch (e) {
      result = null;
    }
    if (!result || !result.ok) {
      toast((result && result.message) || '백업을 만들지 못했습니다');
      return;
    }
    openSheet('' +
      '<div class="sheet-grip"></div>' +
      '<div class="sheet-title">백업 파일을 만들었습니다</div>' +
      '<div class="result-card">' +
        '<div class="result-top"><span class="result-amount">' + esc(result.sizeLabel) + '</span>' +
          '<span class="pill neutral">' + esc(result.scope) + '</span></div>' +
        '<div class="result-place">' + esc(result.name) + '</div>' +
      '</div>' +
      '<div class="warn">이 파일에는 개인 지출 기록과 사진이 들어 있습니다. 보관에 주의해 주세요.</div>' +
      '<div class="sheet-desc" style="margin-top:10px">지출 ' + result.entries + '건 · 사진 ' + result.photos +
        '장 · 문서 ' + result.docs + '개</div>' +
      '<div class="sheet-btns">' +
        '<button class="solid-btn" data-act="saveBackup" data-name="' + esc(result.name) + '">폰에 저장</button>' +
        '<button class="ghost-btn" data-act="shareBackup" data-name="' + esc(result.name) + '">공유하기</button>' +
        '<button class="ghost-btn" data-act="closeSheet">닫기</button>' +
      '</div>');
  }

  function restoreBackup() {
    if (!isBridge()) {
      toast('복원은 앱에서 할 수 있습니다');
      return;
    }
    try {
      window.TripBridge.restoreBackup();
      toast('백업 파일을 골라 주세요');
    } catch (e) {
      toast('복원을 시작하지 못했습니다');
    }
  }

  // ------------------------------------------------------------ PDF 내보내기

  /** 지출이 있는 날짜만 — 엑셀·PDF 의 '하루만' 목록에 쓴다. */
  function pdfDates() {
    var days = (state && state.days) || [];
    return days.filter(function (d) { return d.entries && d.entries.length; });
  }

  function pdfStats() {
    var days = (state && state.days) || [];
    if (pdfChoice.scope === 'day') {
      var list = pdfDates();
      var picked = null;
      for (var i = 0; i < list.length; i++) if (list[i].date === pdfChoice.date) picked = list[i];
      if (!picked && list.length) picked = list[0];
      if (!picked) return { total: 0, card: 0, cash: 0, count: 0, photos: 0, date: '' };
      var photos = 0;
      picked.entries.forEach(function (e) { photos += (e.photos || []).length; });
      return {
        total: picked.total, card: picked.card, cash: picked.cash,
        count: picked.entries.length, photos: photos, date: picked.date
      };
    }
    var allPhotos = 0;
    days.forEach(function (d) { d.entries.forEach(function (e) { allPhotos += (e.photos || []).length; }); });
    return {
      total: state.total, card: state.card, cash: state.cash,
      count: state.count, photos: allPhotos, date: ''
    };
  }

  function pdfDayLabel(d) {
    var no = d.dayNo > 0 ? d.dayNo + '일차 · ' : '기간 밖 · ';
    return no + d.mmdd + ' (' + d.weekday + ') · ' + d.entries.length + '건';
  }

  function pdfSumHtml(stats) {
    var photoLine = pdfChoice.photos
      ? (stats.photos ? '사진 ' + stats.photos + '장을 작게 줄여 넣습니다' : '이 기간에 넣을 사진이 없습니다')
      : '사진 없이 표만 만듭니다';
    return '' +
      '<div class="result-top">' +
        '<span class="result-amount">' + won(stats.total) + '</span>' +
        '<span class="pill neutral">' + stats.count + '건</span>' +
      '</div>' +
      '<div class="result-place">카드 ' + won(stats.card) + ' · 현금 ' + won(stats.cash) + '</div>' +
      '<div class="pdf-sum-note">' + esc(photoLine) + '</div>';
  }

  function pdfSheet() {
    if (!state || !state.trip) { toast('여행을 먼저 만들어 주세요'); return; }
    if (!state.count) { toast('내보낼 지출이 없습니다'); return; }
    var days = pdfDates();
    if (pdfChoice.scope === 'day') {
      var found = false;
      for (var i = 0; i < days.length; i++) if (days[i].date === pdfChoice.date) found = true;
      if (!found) pdfChoice.date = days.length ? days[0].date : '';
    }
    renderPdfSheet();
  }

  function renderPdfSheet() {
    var days = pdfDates();
    var stats = pdfStats();
    var picker = pdfChoice.scope === 'day'
      ? '<div class="field"><div class="field-label">내보낼 날짜</div>' +
          '<select id="pdfDate" class="input">' +
            days.map(function (d) {
              return '<option value="' + esc(d.date) + '"' + (d.date === pdfChoice.date ? ' selected' : '') + '>' +
                esc(pdfDayLabel(d)) + '</option>';
            }).join('') +
          '</select></div>'
      : '';

    openSheet('' +
      '<div class="sheet-grip"></div>' +
      '<div class="sheet-title">📄 PDF로 내보내기</div>' +
      '<div class="sheet-desc">정산 표를 A4 PDF로 만듭니다. 사진을 넣어도 원본 그대로가 아니라 ' +
        '<b>작게 줄여</b> 넣습니다.</div>' +

      '<div class="field"><div class="field-label">기간</div>' +
        '<div class="seg pdf-seg">' +
          '<button class="seg-btn' + (pdfChoice.scope === 'all' ? ' active' : '') +
            '" data-act="pdfScope" data-scope="all">여행 기간 전체</button>' +
          '<button class="seg-btn' + (pdfChoice.scope === 'day' ? ' active' : '') +
            '" data-act="pdfScope" data-scope="day">하루만</button>' +
        '</div></div>' +
      picker +

      '<div class="field"><div class="field-label">사진</div>' +
        '<label class="toggle-row">' +
          '<input type="checkbox" id="pdfPhotos"' + (pdfChoice.photos ? ' checked' : '') + '>' +
          '<span class="toggle-text">' +
            '<span class="toggle-title">영수증 · 사진 포함</span>' +
            '<span class="toggle-sub" id="pdfPhotoSub">' + pdfPhotoSub(stats) + '</span>' +
          '</span>' +
        '</label></div>' +

      '<div class="result-card" id="pdfSum">' + pdfSumHtml(stats) + '</div>' +

      '<div class="sheet-btns">' +
        '<button class="solid-btn" data-act="pdfMake">PDF 만들기</button>' +
        '<button class="ghost-btn" data-act="closeSheet">취소</button>' +
      '</div>');

    var dateSelect = document.getElementById('pdfDate');
    if (dateSelect) {
      dateSelect.addEventListener('change', function () {
        pdfChoice.date = dateSelect.value;
        refreshPdfSum();
      });
    }
    var photosBox = document.getElementById('pdfPhotos');
    if (photosBox) {
      photosBox.addEventListener('change', function () {
        pdfChoice.photos = !!photosBox.checked;
        refreshPdfSum();
      });
    }
  }

  function pdfPhotoSub(stats) {
    return stats.photos
      ? '사진 ' + stats.photos + '장 · 긴 변 480px 로 줄여 넣습니다'
      : '이 기간에 붙인 사진이 없습니다';
  }

  function refreshPdfSum() {
    var stats = pdfStats();
    var box = document.getElementById('pdfSum');
    if (box) box.innerHTML = pdfSumHtml(stats);
    var sub = document.getElementById('pdfPhotoSub');
    if (sub) sub.textContent = pdfPhotoSub(stats);
  }

  function pickPdfScope(scope) {
    if (pdfChoice.scope === scope) return;
    pdfChoice.scope = scope === 'day' ? 'day' : 'all';
    if (pdfChoice.scope === 'day') {
      var days = pdfDates();
      var found = false;
      for (var i = 0; i < days.length; i++) if (days[i].date === pdfChoice.date) found = true;
      if (!found) pdfChoice.date = days.length ? days[0].date : '';
    }
    renderPdfSheet();
  }

  function pdfMake() {
    if (!(MODE === 'bridge' && window.TripBridge && typeof window.TripBridge.createPdf === 'function')) {
      toast('PDF 내보내기는 앱에서 할 수 있습니다');
      return;
    }
    var stats = pdfStats();
    if (!stats.count) { toast('내보낼 지출이 없습니다'); return; }
    var dateKey = pdfChoice.scope === 'day' ? stats.date : '';
    var withPhotos = !!pdfChoice.photos;

    toast('PDF를 만드는 중…');
    // 토스트가 먼저 그려지도록 한 박자 쉬고 만든다
    setTimeout(function () {
      var result = null;
      try {
        result = JSON.parse(window.TripBridge.createPdf(dateKey, withPhotos));
      } catch (e) {
        result = null;
      }
      if (!result || !result.ok) {
        toast((result && result.message) || 'PDF를 만들지 못했습니다');
        return;
      }
      toastEl.hidden = true; // '만드는 중' 안내는 결과가 나오면 지운다
      pdfResultSheet(result);
    }, 40);
  }

  function pdfResultSheet(result) {
    openSheet('' +
      '<div class="sheet-grip"></div>' +
      '<div class="sheet-title">PDF를 만들었습니다</div>' +
      '<div class="result-card">' +
        '<div class="result-top">' +
          '<span class="result-amount">' + esc(result.sizeLabel) + '</span>' +
          '<span class="pill neutral">' + esc(result.pages) + '쪽</span>' +
        '</div>' +
        '<div class="result-place">' + esc(result.name) + '</div>' +
      '</div>' +
      '<div class="sheet-desc" style="margin-top:10px">' + esc(result.scope) + ' · 지출 ' +
        result.entries + '건' + (result.photos ? ' · 사진 ' + result.photos + '장' : '') + '</div>' +
      '<div class="sheet-btns">' +
        '<button class="solid-btn" data-act="savePdf" data-name="' + esc(result.name) + '">폰에 저장</button>' +
        '<button class="ghost-btn" data-act="sharePdf" data-name="' + esc(result.name) + '">공유하기</button>' +
        '<button class="ghost-btn" data-act="closeSheet">닫기</button>' +
      '</div>');
  }

  // ------------------------------------------------------------ 클릭 처리

  document.addEventListener('click', function (ev) {
    var overlay = ev.target.classList && ev.target.classList.contains('overlay') ? ev.target : null;
    if (overlay) { closeSheet(); return; }

    var el = ev.target.closest ? ev.target.closest('[data-act]') : null;
    if (!el || el.disabled) return;
    var act = el.getAttribute('data-act');

    switch (act) {
      case 'prevTrip': shiftTrip(-1); break;
      case 'nextTrip': shiftTrip(1); break;
      case 'tripList': tripListSheet(); break;
      case 'tripForm': tripFormSheet(el.getAttribute('data-mode') || 'new'); break;
      case 'pickTrip':
        var picked = call('selectTrip', [el.getAttribute('data-id')]);
        if (picked) { applyState(picked); closeSheet(); }
        break;
      case 'saveTrip': saveTrip(el); break;
      case 'askDeleteTrip': askDeleteTrip(el.getAttribute('data-id')); break;
      case 'doDeleteTrip':
        var afterTrip = call('deleteTrip', [el.getAttribute('data-id')]);
        if (afterTrip) { applyState(afterTrip); closeSheet(); toast('여행을 지웠습니다'); }
        break;
      case 'add': entrySheet(null, el.getAttribute('data-date'), '내역 추가'); break;
      case 'edit': entrySheet(findEntry(el.getAttribute('data-id')), null); break;
      case 'saveEntry': saveEntry(el); break;
      case 'askDeleteEntry': askDeleteEntry(el.getAttribute('data-id')); break;
      case 'doDeleteEntry':
        var afterDelete = call('deleteEntry', [el.getAttribute('data-id')]);
        if (afterDelete) { applyState(afterDelete); closeSheet(); toast('지웠습니다 · 총 ' + won(afterDelete.total)); }
        break;
      case 'pickMethod': pickMethod(el); break;
      case 'addPhotos': addPhotosRequest(); break;
      case 'removePhoto': removePhoto(Number(el.getAttribute('data-i'))); break;
      case 'viewPhoto':
        var owner = findEntry(el.getAttribute('data-id'));
        if (owner && owner.photos && owner.photos.length) {
          openViewer(owner.photos, Number(el.getAttribute('data-i')) || 0,
            owner.place + ' · ' + won(owner.amount));
        }
        break;
      case 'closeViewer': closeViewer(); break;
      case 'toggleZoom': viewerToggleZoom(); break;
      case 'viewerPrev': viewerNav(-1); break;
      case 'viewerNext': viewerNav(1); break;
      case 'addDoc': addDocRequest(); break;
      case 'openDoc': openDocRequest(el.getAttribute('data-id')); break;
      case 'askDeleteDoc': askDeleteDoc(el.getAttribute('data-id')); break;
      case 'doDeleteDoc':
        var afterDoc = call('deleteDoc', [el.getAttribute('data-id')]);
        if (afterDoc) { applyState(afterDoc); closeSheet(); toast('문서를 지웠습니다'); }
        break;
      case 'pdfSheet': pdfSheet(); break;
      case 'pdfScope': pickPdfScope(el.getAttribute('data-scope')); break;
      case 'pdfMake': pdfMake(); break;
      case 'savePdf':
        try { window.TripBridge.savePdf(el.getAttribute('data-name')); } catch (e) { toast('저장할 곳을 열지 못했습니다'); }
        break;
      case 'sharePdf':
        try { window.TripBridge.sharePdf(el.getAttribute('data-name')); } catch (e) { toast('공유할 앱을 열지 못했습니다'); }
        break;
      case 'backupSheet': backupSheet(); break;
      case 'makeBackup': makeBackup(el.getAttribute('data-all') === '1'); break;
      case 'saveBackup':
        try { window.TripBridge.saveBackup(el.getAttribute('data-name')); } catch (e) { toast('저장할 곳을 열지 못했습니다'); }
        break;
      case 'shareBackup':
        try { window.TripBridge.shareBackup(el.getAttribute('data-name')); } catch (e) { toast('공유할 앱을 열지 못했습니다'); }
        break;
      case 'restoreBackup': restoreBackup(); break;
      case 'sms': smsSheet(''); break;
      case 'paste':
        if (window.TripBridge && window.TripBridge.requestClipboard) {
          try {
            window.TripBridge.requestClipboard();
            toast('클립보드에서 가져오는 중…');
          } catch (e) {
            toast('입력창을 길게 눌러 붙여넣어 주세요');
          }
        } else {
          toast('입력창을 길게 눌러 붙여넣어 주세요');
        }
        break;
      case 'clearSms':
        var area = document.getElementById('smsText');
        if (area) { area.value = ''; area.focus(); }
        break;
      case 'analyze': analyzeSms(); break;
      case 'register': registerParsed(el); break;
      case 'backToSms': smsSheet(lastSms); break;
      case 'closeSheet': closeSheet(); break;
    }
  });

  // ------------------------------------------------------------ 안드로이드에서 부르는 창구

  window.TripApp = {
    onSharedText: function (text) {
      smsSheet(text || '');
      if (text && text.trim()) analyzeSms();
    },
    onClipboard: function (text) {
      var area = document.getElementById('smsText');
      if (area) {
        area.value = text || '';
        toast(text ? '붙여넣었습니다' : '클립보드가 비어 있습니다');
      } else if (text) {
        smsSheet(text);
        analyzeSms();
      }
    },
    /** 안드로이드가 고른 사진을 넘겨 준다: [{name, url, thumb}] */
    onPhotosPicked: function (list) {
      if (!list || !list.length) return;
      var known = {};
      sheetPhotos.forEach(function (p) { known[p.name] = true; });
      list.forEach(function (p) {
        if (!p || !p.name || known[p.name]) return;
        known[p.name] = true;
        sheetPhotos.push({ name: p.name, url: p.url, thumb: p.thumb });
      });
      renderPhotoStrip();
      toast('사진 ' + list.length + '장을 붙였습니다');
    },
    onState: function (next) { applyState(next); },
    onRestoreResult: function (result) {
      if (!result || !result.ok) {
        toast((result && result.message) || '복원하지 못했습니다');
        return;
      }
      if (result.state) applyState(result.state);
      closeSheet();
      toast('복원했습니다 · 지출 ' + result.entries + '건 · 사진 ' + result.photos + '장 · 문서 ' + result.docs + '개');
    },
    onPickerMessage: function (message) { toast(message); },
    handleBack: function () {
      if (viewer) { closeViewer(); return true; }
      if (sheetOpen()) { closeSheet(); return true; }
      return false;
    }
  };

  // ------------------------------------------------------------ 시작

  var booted = false;
  function boot() {
    if (booted) return;
    booted = true;

    // 1) 안드로이드 다리
    try {
      var view = callBridge('appReady', []);
      if (view && view.ok) { MODE = 'bridge'; applyState(view); return; }
    } catch (e) {
      bridgeError = String((e && e.message) || e);
      console.error('appReady 실패 — 기기 저장 모드로 시작합니다', e);
    }

    // 2) 미리보기용 상태
    if (window.__PREVIEW_STATE__) { MODE = 'preview'; applyState(window.__PREVIEW_STATE__); return; }

    // 3) 이 파일 안의 저장소 (다리가 없어도 화면이 멈추지 않는다)
    MODE = 'local';
    var local = localCall('appReady', []);
    if (local && local.ok) { applyState(local); return; }

    // 4) 그마저 안 되면 안내 카드 (무한 '불러오는 중…' 은 없다)
    appEl.innerHTML = '<section class="card empty">' +
      '<div class="empty-ico">✈️</div>' +
      '<div class="empty-title">화면을 열지 못했습니다</div>' +
      '<div class="empty-desc">앱을 다시 실행해 주세요. 계속되면 앱을 지우고 다시 설치해 주세요.</div>' +
      '</section>';
  }

  document.getElementById('openSms').addEventListener('click', function () { smsSheet(''); });
  document.getElementById('openEntry').addEventListener('click', function () { manualSheet(); });

  window.addEventListener('load', boot);
  if (document.readyState === 'complete') boot();
  else document.addEventListener('DOMContentLoaded', boot);
})();
