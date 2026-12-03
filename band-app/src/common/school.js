// Pure logic shared by the page and the tests. Mirrors Status.kt (hero/shownDay) in phone-app.
//
// Data format (sent by the phone app, stored as-is):
// {"v":1,"u":<updated ms>,"d":{"1":[[subject,room,start,end],...]},"g":[[subject,value,date],...]}
// Day keys: 1 = Monday ... 7 = Sunday. Times "HH:MM". Dates "YYYY-MM-DD".

const DAY_SHORT = ['пн', 'вт', 'ср', 'чт', 'пт', 'сб', 'вс']
const DAY_TITLE = ['Пн', 'Вт', 'Ср', 'Чт', 'Пт', 'Сб', 'Вс']
const MONTHS = ['января', 'февраля', 'марта', 'апреля', 'мая', 'июня', 'июля', 'августа',
  'сентября', 'октября', 'ноября', 'декабря']

function pad(n) {
  return n < 10 ? '0' + n : '' + n
}

export function mins(s) {
  const p = String(s || '').split(':')
  return parseInt(p[0], 10) * 60 + parseInt(p[1], 10)
}

function dayOfWeek(date) {
  const d = date.getDay()
  return d === 0 ? 7 : d
}

function addDays(date, n) {
  return new Date(date.getFullYear(), date.getMonth(), date.getDate() + n)
}

const CANCELLED = 'отменён'

function iso(date) {
  return date.getFullYear() + '-' + pad(date.getMonth() + 1) + '-' + pad(date.getDate())
}

function lesson(a) {
  return { subject: a[0], room: a[1] || '', start: a[2], end: a[3], note: a[4] || '' }
}

function byStart(x, y) {
  return mins(x.start) - mins(y.start)
}

/** The weekly template (typed on the phone, or the diary's typical week). */
export function lessonsOn(data, dow) {
  return ((data && data.d && data.d[String(dow)]) || []).map(lesson).sort(byStart)
}

/** Everything on that date: the diary's real day ("dd" within "dr"), else the template. */
export function lessonsAll(data, date) {
  const key = iso(date)
  const dr = data && data.dr
  if (dr && key >= dr[0] && key <= dr[1]) return ((data.dd && data.dd[key]) || []).map(lesson).sort(byStart)
  return lessonsOn(data, dayOfWeek(date))
}

/** Lessons that actually happen that day (cancelled ones left out). */
export function lessonsFor(data, date) {
  return lessonsAll(data, date).filter(l => l.note !== CANCELLED)
}

function same(a, b) {
  return !!a && !!b && a.start === b.start && a.subject === b.subject
}

/** Homework for a subject on a date, joined into one line. */
function homeworkFor(data, subject, date) {
  const key = iso(date)
  return ((data && data.h) || []).filter(h => h[0] === subject && h[2] === key).map(h => h[1]).join('; ')
}

/** The school's rule: 5 from 4.51, 4 from 3.51, 3 from 2.51. */
export function levelOf(avg) {
  if (avg >= 4.51) return 5
  if (avg >= 3.51) return 4
  if (avg >= 2.51) return 3
  return 2
}

function shortSubject(s) {
  return s.length <= 8 ? s : s.slice(0, 5).trim() + '.'
}

function gradeClass(v) {
  if (v === '5') return 'g5'
  if (v === '4') return 'g4'
  if (v === '3') return 'g3'
  if (v === '2' || v === '1') return 'g2'
  return 'gx'
}

function lessonSub(l) {
  return (l.room ? 'каб. ' + l.room + ' · ' : '') + l.start + '–' + l.end
}

/** 1 урок, 2 урока, 5 уроков */
export function plural(n, one, few, many) {
  const a = n % 100
  const b = n % 10
  if (a >= 11 && a <= 14) return many
  if (b === 1) return one
  if (b >= 2 && b <= 4) return few
  return many
}

/** Font size class for the giant number: short digits are huge, "1:10" smaller, words smallest. */
function bigClass(big) {
  if (/^\d{1,2}$/.test(big)) return 'b1'
  if (/^[\d:]+$/.test(big)) return 'b2'
  return 'b3'
}

/** "24 мин" / "1:25 ч" for a countdown of `m` minutes. */
function countdown(m) {
  if (m >= 60) return { big: Math.floor(m / 60) + ':' + pad(m % 60), unit: 'ч' }
  return { big: String(m), unit: 'мин' }
}

/** Everything the page shows, computed for the moment `now`. */
export function buildView(data, now) {
  const t = now.getHours() * 60 + now.getMinutes() + now.getSeconds() / 60
  const today = lessonsFor(data, now)
  const current = today.find(l => t >= mins(l.start) && t < mins(l.end)) || null
  let next = today.find(l => mins(l.start) > t) || null
  let nextDays = 0
  if (!next) {
    for (let i = 1; i <= 7; i++) {
      const first = lessonsFor(data, addDays(now, i))[0]
      if (first) {
        next = first
        nextDays = i
        break
      }
    }
  }

  // ---- nothing received from the phone yet: say exactly what to do
  if (!data) {
    return {
      date: DAY_TITLE[dayOfWeek(now) - 1] + ', ' + now.getDate() + ' ' + MONTHS[now.getMonth()],
      clock: pad(now.getHours()) + ':' + pad(now.getMinutes()),
      hero: {
        label: 'Нет данных', big: 'Жду', bigCls: 'b3', unit: '', progress: -1,
        nowLine: 'с телефона ещё ничего не пришло',
        nextLabel: 'Что сделать', nextTitle: 'Открой «Уроки» на телефоне',
        nextSub: 'и нажми строку «Браслет»', dayLine: '',
      },
      listTitle: '', rows: [], gradeRows: [], avgRows: [], topMarks: [], foot: '',
    }
  }

  // ---- hero
  const hero = { label: '', big: '', unit: '', progress: -1, nowLine: '', nextLabel: '', nextTitle: '', nextSub: '', hw: '' }
  const total = today.length
  if (current) {
    const s = mins(current.start)
    const e = mins(current.end)
    const cd = countdown(Math.max(1, Math.ceil(e - t)))
    hero.label = 'До звонка'
    hero.big = cd.big
    hero.unit = cd.unit
    hero.progress = Math.min(1, Math.max(0, (t - s) / Math.max(1, e - s)))
    hero.nowLine = current.subject + ' · ' + (today.indexOf(current) + 1) + ' из ' + total
    if (next && nextDays === 0) {
      hero.nextLabel = 'Дальше'
      hero.nextTitle = next.subject
      hero.nextSub = lessonSub(next)
    } else {
      hero.nextLabel = 'Потом'
      hero.nextTitle = 'Домой'
      hero.nextSub = 'это последний урок'
    }
  } else if (next && nextDays === 0) {
    const first = !today.some(l => mins(l.end) <= mins(next.start))
    const cd = countdown(Math.max(1, Math.ceil(mins(next.start) - t)))
    hero.label = first ? 'До 1-го урока' : 'До урока'
    hero.big = cd.big
    hero.unit = cd.unit
    hero.nextLabel = first ? 'Первый' : 'Следующий'
    hero.nowLine = first
      ? total + ' ' + plural(total, 'урок', 'урока', 'уроков') + ' сегодня'
      : 'перемена · дальше ' + (today.indexOf(next) + 1) + ' из ' + total
    hero.nextTitle = next.subject
    hero.nextSub = lessonSub(next)
  } else {
    hero.label = today.length ? 'На сегодня' : 'Сегодня'
    if (!next) {
      hero.big = 'Пусто'
      hero.nextLabel = 'Расписание'
      hero.nextTitle = 'Пока пусто'
      hero.nextSub = 'добавь уроки на телефоне'
    } else {
      hero.big = today.length ? 'Всё' : 'Отдых'
      if (total) hero.nowLine = total + ' ' + plural(total, 'урок', 'урока', 'уроков') + ' позади'
      hero.nextLabel = nextDays === 1 ? 'Завтра' : 'В ' + DAY_SHORT[dayOfWeek(addDays(now, nextDays)) - 1]
      hero.nextTitle = next.subject
      hero.nextSub = lessonSub(next)
    }
  }

  hero.bigCls = bigClass(hero.big)
  // homework for the lesson shown in the "next" card
  if (next && hero.nextTitle === next.subject) hero.hw = homeworkFor(data, next.subject, addDays(now, nextDays))

  // ---- one line about the whole day (what the list below doesn't say at a glance)
  const lastEnd = l => l.reduce((m, x) => (mins(x.end) > mins(m) ? x.end : m), l[0].end)
  if (current || (next && nextDays === 0)) {
    hero.dayLine = 'домой в ' + lastEnd(today)
  } else if (next) {
    const nd = lessonsFor(data, addDays(now, nextDays))
    hero.dayLine = nd.length + ' ' + plural(nd.length, 'урок', 'урока', 'уроков') + ', до ' + lastEnd(nd)
  } else {
    hero.dayLine = ''
  }

  // ---- the day to list: today, or the next school day once today is over
  const listDays = !current && nextDays > 0 ? nextDays : 0
  const listDate = addDays(now, listDays)
  const list = lessonsAll(data, listDate) // cancelled ones shown, struck out
  const listTitle = listDays === 0 ? 'Сегодня' : listDays === 1 ? 'Завтра' : DAY_TITLE[dayOfWeek(listDate) - 1]
  const rows = list.map((l, i) => {
    let state = ''
    if (l.note === CANCELLED) state = 'cx'
    else if (listDays === 0) {
      if (same(l, current)) state = 'now'
      else if (mins(l.end) <= t) state = 'past'
    }
    if (!state && listDays === 0 && same(l, next)) state = 'next'
    const dot = state === 'now' ? 'dnow' : state === 'past' || state === 'cx' ? 'dpast' : 'dnext'
    // time: accent for now/next; subject: accent only for now
    const tcls = state === 'now' || state === 'next' ? 'now' : state === 'cx' ? 'past' : state
    const scls = state === 'next' ? '' : state
    const note = l.note === CANCELLED ? 'отменён' : l.note
    return { n: String(i + 1), subject: l.subject, room: l.room, start: l.start, state, dot, tcls, scls, note }
  })

  // ---- grades as tiles, two per row
  const grades = ((data && data.g) || [])
    .map(a => ({ subject: a[0], value: String(a[1]), date: a[2] || '' }))
    .sort((x, y) => (x.date < y.date ? 1 : x.date > y.date ? -1 : 0))
    .slice(0, 12)
    .map(g => ({ value: g.value, subject: shortSubject(g.subject), cls: gradeClass(g.value) }))
  // the 4 newest, for the strip at the very top of the watch screen
  const topMarks = grades.slice(0, 4).map(g => ({ value: g.value, cls: g.cls, subject: g.subject.slice(0, 3) }))
  const gradeRows = []
  for (let i = 0; i < grades.length; i += 2) gradeRows.push({ a: grades[i], b: grades[i + 1] || null })

  // ---- average per subject: sent by the phone ("a", over ALL grades), else computed from "g"
  let avg = (data && data.a) || null
  if (!avg) {
    const by = {}
    ;((data && data.g) || []).forEach(a => {
      const n = parseInt(a[1], 10)
      if (n >= 1 && n <= 5) (by[a[0]] = by[a[0]] || []).push(n)
    })
    avg = Object.keys(by).sort().map(k => [k, by[k].reduce((x, y) => x + y, 0) / by[k].length])
  }
  const avgRows = avg.map(a => ({
    subject: a[0],
    value: Number(a[1]).toFixed(2),
    cls: gradeClass(String(levelOf(Number(a[1])))),
  }))

  let foot = ''
  if (data && data.u) {
    const u = new Date(data.u)
    foot = 'обновлено ' + pad(u.getDate()) + '.' + pad(u.getMonth() + 1) + ' в ' + pad(u.getHours()) + ':' + pad(u.getMinutes())
  }

  return {
    date: DAY_TITLE[dayOfWeek(now) - 1] + ', ' + now.getDate() + ' ' + MONTHS[now.getMonth()],
    clock: pad(now.getHours()) + ':' + pad(now.getMinutes()),
    hero,
    listTitle: listTitle.toUpperCase(),
    rows,
    gradeRows,
    avgRows,
    topMarks,
    foot,
  }
}

/** Bytes -> string (UTF-8), for when the link hands us raw bytes instead of text. */
function utf8(bytes) {
  let out = ''
  for (let i = 0; i < bytes.length; ) {
    const c = bytes[i++] & 0xff
    if (c < 0x80) out += String.fromCharCode(c)
    else if (c < 0xe0) out += String.fromCharCode(((c & 0x1f) << 6) | (bytes[i++] & 0x3f))
    else if (c < 0xf0) out += String.fromCharCode(((c & 0x0f) << 12) | ((bytes[i++] & 0x3f) << 6) | (bytes[i++] & 0x3f))
    else {
      const cp = ((c & 0x07) << 18) | ((bytes[i++] & 0x3f) << 12) | ((bytes[i++] & 0x3f) << 6) | (bytes[i++] & 0x3f)
      const v = cp - 0x10000
      out += String.fromCharCode(0xd800 + (v >> 10), 0xdc00 + (v & 0x3ff))
    }
  }
  return out
}

/** Normalises whatever the link delivered: text, object, {data: ...} wrapper, bytes. */
function unwrap(raw) {
  let x = raw
  for (let i = 0; i < 3; i++) {
    if (x && typeof x === 'object' && !Array.isArray(x) && x.v === undefined && x.data !== undefined) x = x.data
  }
  if (typeof ArrayBuffer !== 'undefined' && x instanceof ArrayBuffer) x = new Uint8Array(x)
  if (x && typeof x === 'object' && x.v === undefined && typeof x.length === 'number') x = utf8(Array.from(x))
  return x
}

/** Accepts what the phone sent; returns valid data or null. */
export function parseIncoming(raw) {
  let obj = unwrap(raw)
  if (typeof obj === 'string') {
    try {
      obj = JSON.parse(obj)
    } catch (e) {
      return null
    }
  }
  if (!obj || obj.v !== 1 || typeof obj.d !== 'object') return null
  return obj
}

/** {"t":"status","text":"..."} from the phone (e.g. while it refreshes the diary) -> text, else null. */
export function parseStatus(raw) {
  let obj = unwrap(raw)
  if (typeof obj === 'string') {
    try {
      obj = JSON.parse(obj)
    } catch (e) {
      return null
    }
  }
  return obj && obj.t === 'status' && typeof obj.text === 'string' ? obj.text : null
}

/** Short description of a received message for the on-screen link diagnostics. */
export function describeIncoming(raw) {
  const x = unwrap(raw)
  const kind = Array.isArray(raw) ? 'массив' : typeof raw
  const text = typeof x === 'string' ? x : JSON.stringify(x) || ''
  return kind + ' ' + text.length + ' «' + text.slice(0, 18) + '»'
}
