/* 여행비 정산기 — PDF 정산 보고서.
 * 화면 상태(state) 하나로 인쇄용 HTML 문서를 만든다. 계산은 다시 하지 않고 상태의 합계를 그대로 쓴다.
 * 사진은 'trip-photo:파일이름' 자리표시로 넣고, 안드로이드(PdfReport.kt)가 인쇄 직전에 실제 사진으로 바꾼다.
 */
(function () {
  'use strict';

  function esc(s) {
    return String(s == null ? '' : s)
      .replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;')
      .replace(/"/g, '&quot;').replace(/'/g, '&#39;');
  }

  function won(n) { return Number(n || 0).toLocaleString('ko-KR') + '원'; }

  var CSS = [
    '@page { size: A4; margin: 14mm 12mm; }',
    '* { box-sizing: border-box; }',
    'body { margin: 0; color: #12233A; font-family: sans-serif; font-size: 10.5pt; line-height: 1.4;',
    '  -webkit-print-color-adjust: exact; print-color-adjust: exact; }',
    'h1 { margin: 0; font-size: 19pt; overflow-wrap: anywhere; }',
    'h2 { margin: 18px 0 6px; font-size: 12.5pt; break-after: avoid; }',
    '.sub { margin-top: 3px; color: #5A6B82; }',
    'table { width: 100%; border-collapse: collapse; table-layout: fixed; }',
    'th, td { border: 1px solid #CBD6E4; padding: 5px 7px; text-align: left; vertical-align: top;',
    '  overflow-wrap: anywhere; }',
    'th { background: #EAF0F8; font-size: 9.5pt; }',
    'tr { break-inside: avoid; }',
    '.num { text-align: right; white-space: nowrap; }',
    '.summary { margin-top: 14px; }',
    '.summary td { font-size: 14pt; font-weight: 700; }',
    '.c-time { width: 12%; } .c-method { width: 10%; } .c-amount { width: 20%; }',
    '.c-place { width: 33%; } .c-memo { width: 25%; }',
    '.day-total td { background: #F5F8FC; font-weight: 700; }',
    '.photos { break-before: page; }',
    '.photos h2 { margin-top: 0; }',
    'figure { margin: 0 0 12px; break-inside: avoid; text-align: center; }',
    'figure img { max-width: 100%; max-height: 115mm; }',
    'figcaption { margin-top: 3px; color: #5A6B82; font-size: 9.5pt; overflow-wrap: anywhere; }'
  ].join('\n');

  function daysAscending(state) {
    return (state.days || []).slice().sort(function (a, b) { return a.date < b.date ? -1 : 1; });
  }

  function dayHtml(d) {
    var rows = d.entries.map(function (e) {
      return '<tr>' +
        '<td>' + esc(e.time || '-') + '</td>' +
        '<td>' + esc(e.place || '사용처 없음') + '</td>' +
        '<td>' + esc(e.memo) + '</td>' +
        '<td>' + esc(e.methodLabel) + '</td>' +
        '<td class="num">' + won(e.amount) + '</td>' +
      '</tr>';
    }).join('');
    var title = d.mmdd + ' (' + d.weekday + ')' + (d.dayNo > 0 ? ' · ' + d.dayNo + '일차' : ' · 기간 밖');
    return '<h2>' + esc(title) + '</h2>' +
      '<table>' +
        '<colgroup><col class="c-time"><col class="c-place"><col class="c-memo"><col class="c-method"><col class="c-amount"></colgroup>' +
        '<thead><tr><th>시각</th><th>사용처</th><th>메모</th><th>결제</th><th class="num">금액</th></tr></thead>' +
        '<tbody>' + rows +
          '<tr class="day-total"><td colspan="4">소계 (카드 ' + won(d.card) + ' · 현금 ' + won(d.cash) + ')</td>' +
          '<td class="num">' + won(d.total) + '</td></tr>' +
        '</tbody>' +
      '</table>';
  }

  function photosHtml(days) {
    var figures = [];
    days.forEach(function (d) {
      d.entries.forEach(function (e) {
        (e.photos || []).forEach(function (p, i) {
          if (!p || !p.name) return;
          var caption = d.mmdd + ' · ' + (e.place || '사용처 없음') + ' · ' + won(e.amount) +
            (e.photos.length > 1 ? ' (' + (i + 1) + '/' + e.photos.length + ')' : '');
          figures.push('<figure><img src="trip-photo:' + esc(p.name) + '" alt="첨부 사진">' +
            '<figcaption>' + esc(caption) + '</figcaption></figure>');
        });
      });
    });
    if (!figures.length) return '';
    return '<section class="photos"><h2>영수증 · 여행 사진</h2>' + figures.join('') + '</section>';
  }

  function photoCount(state) {
    var n = 0;
    (state.days || []).forEach(function (d) {
      d.entries.forEach(function (e) { n += (e.photos || []).length; });
    });
    return n;
  }

  /** 파일 이름(= 인쇄 작업 이름). 파일 이름에 못 쓰는 글자는 뺀다. */
  function fileName(state) {
    var name = String(state.trip.name || '').replace(/[\\\/:*?"<>|\u0000-\u001f]/g, ' ')
      .replace(/\s+/g, ' ').trim() || '여행';
    return name + '_정산_' + String(state.today || '').replace(/-/g, '');
  }

  function build(state, withPhotos) {
    var days = daysAscending(state);
    return '<!doctype html><html lang="ko"><head><meta charset="utf-8">' +
      '<title>' + esc(fileName(state)) + '</title><style>' + CSS + '</style></head><body>' +
      '<h1>' + esc(state.trip.name) + ' 정산 내역</h1>' +
      '<div class="sub">기간 ' + esc(state.trip.period) + ' · 작성일 ' + esc(state.today) + '</div>' +
      '<table class="summary">' +
        '<thead><tr><th>총 지출</th><th>카드</th><th>현금</th><th>건수</th></tr></thead>' +
        '<tbody><tr><td>' + won(state.total) + '</td><td>' + won(state.card) + '</td>' +
        '<td>' + won(state.cash) + '</td><td>' + Number(state.count || 0) + '건</td></tr></tbody>' +
      '</table>' +
      days.map(dayHtml).join('') +
      (withPhotos ? photosHtml(days) : '') +
      '</body></html>';
  }

  window.TripReport = { build: build, fileName: fileName, photoCount: photoCount };
})();
