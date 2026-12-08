import { test } from 'node:test'
import assert from 'node:assert/strict'
import { buildView, parseIncoming, parseStatus, levelOf, lessonsFor } from '../src/common/school.js'

// Monday 30 Nov 2026
const data = {
  v: 1,
  u: new Date(2026, 10, 30, 7, 5).getTime(),
  d: {
    1: [['Физика', '214', '09:25', '10:10'], ['Алгебра', '301', '08:30', '09:15']],
    3: [['История', '', '08:30', '09:15']],
  },
  g: [['Алгебра', '5', '2026-11-30'], ['Русский язык', '4', '2026-11-29'], ['Физика', '3', '2026-11-28']],
}
const at = (h, m, day = 30) => new Date(2026, 10, day, h, m)

test('before school: countdown to the first lesson', () => {
  const v = buildView(data, at(7, 0))
  assert.equal(v.hero.label, 'До 1-го урока')
  assert.equal(v.hero.big, '1:30')
  assert.equal(v.hero.unit, 'ч')
  assert.equal(v.hero.nextTitle, 'Алгебра')
  assert.equal(v.hero.nextSub, 'каб. 301 · 08:30–09:15')
  assert.equal(v.hero.progress, -1)
  assert.equal(v.date, 'Пн, 30 ноября')
  assert.equal(v.foot, 'обновлено 30.11 в 07:05')
})

test('during a lesson: minutes to the bell + progress', () => {
  const v = buildView(data, at(8, 40))
  assert.equal(v.hero.label, 'До звонка')
  assert.equal(v.hero.big, '35')
  assert.equal(v.hero.unit, 'мин')
  assert.ok(Math.abs(v.hero.progress - 10 / 45) < 1e-9)
  assert.equal(v.hero.nextTitle, 'Физика')
  assert.deepEqual(v.rows.map(r => [r.state, r.dot]), [['now', 'dnow'], ['next', 'dnext']])
  assert.equal(v.listTitle, 'Сегодня')
  assert.equal(v.hero.dayLine, 'домой в 10:10')
  assert.deepEqual(v.rows.map(r => [r.tcls, r.scls]), [['now', 'now'], ['now', '']])
})

test('last lesson says go home', () => {
  const v = buildView(data, at(9, 30))
  assert.equal(v.hero.nextTitle, 'Домой')
})

test('break', () => {
  const v = buildView(data, at(9, 20))
  assert.equal(v.hero.label, 'До урока')
  assert.equal(v.hero.big, '5')
})

test('after school: list switches to the next school day', () => {
  const v = buildView(data, at(12, 0))
  assert.equal(v.hero.big, 'Всё')
  assert.equal(v.hero.nextLabel, 'В ср')
  assert.equal(v.hero.nextTitle, 'История')
  assert.equal(v.listTitle, 'Ср')
  assert.deepEqual(v.rows.map(r => r.subject), ['История'])
  assert.equal(v.hero.dayLine, '1 урок, до 09:15')
})

test('tuesday says tomorrow', () => {
  const v = buildView(data, new Date(2026, 11, 1, 10, 0)) // Tue 1 Dec, no lessons
  assert.equal(v.hero.label, 'Сегодня')
  assert.equal(v.hero.big, 'Отдых')
  assert.equal(v.hero.nextLabel, 'Завтра')
  assert.equal(v.listTitle, 'Завтра')
})

test('grades as tiles, two per row, newest first', () => {
  const v = buildView(data, at(7, 0))
  assert.equal(v.gradeRows.length, 2)
  assert.deepEqual([v.gradeRows[0].a.value, v.gradeRows[0].a.cls, v.gradeRows[0].b.subject], ['5', 'g5', 'Русск.'])
  assert.equal(v.gradeRows[1].b, null)
})

test('nothing from the phone yet', () => {
  const v = buildView(null, at(7, 0))
  assert.equal(v.hero.big, 'Жду')
  assert.equal(v.hero.nextTitle, 'Открой «Звонок» на телефоне')
  assert.equal(v.rows.length, 0)
})

test('phone sent an empty schedule', () => {
  const v = buildView({ v: 1, d: {}, g: [] }, at(7, 0))
  assert.equal(v.hero.big, 'Пусто')
})

test('parseIncoming: bytes, wrappers', () => {
  const json = JSON.stringify(data)
  const bytes = Array.from(new TextEncoder().encode(json))
  assert.equal(parseIncoming(bytes).d[1].length, 2)
  assert.equal(parseIncoming(new Uint8Array(bytes)).d[1].length, 2)
  assert.equal(parseIncoming({ data: json }).d[1].length, 2)
  assert.equal(parseIncoming({ data: { data: data } }).d[1].length, 2)
})

test('newest marks for the top strip', () => {
  const v = buildView(data, at(7, 0))
  assert.deepEqual(v.topMarks, [
    { value: '5', cls: 'g5', subject: 'Алг' },
    { value: '4', cls: 'g4', subject: 'Рус' },
    { value: '3', cls: 'g3', subject: 'Физ' },
  ])
})

test('status messages from the phone', () => {
  assert.equal(parseStatus(JSON.stringify({ t: 'status', text: 'Обновляю дневник…' })), 'Обновляю дневник…')
  assert.equal(parseStatus({ data: { t: 'status', text: 'ok' } }), 'ok')
  assert.equal(parseStatus(JSON.stringify(data)), null)
})

test('dated diary days win over the weekly template; cancelled are listed but not counted', () => {
  const d = {
    ...data,
    dd: { '2026-11-30': [['Химия', '5', '08:30', '09:15'], ['Физика', '214', '09:25', '10:10', 'отменён']] },
    dr: ['2026-11-30', '2026-12-06'],
    h: [['Химия', '§12, упр. 3', '2026-11-30']],
  }
  assert.deepEqual(lessonsFor(d, at(7, 0)).map(l => l.subject), ['Химия'])
  const v = buildView(d, at(7, 0))
  assert.equal(v.hero.nextTitle, 'Химия')
  assert.equal(v.hero.hw, '§12, упр. 3')
  assert.deepEqual(v.rows.map(r => [r.subject, r.state, r.note]), [['Химия', 'next', ''], ['Физика', 'cx', 'отменён']])
  // Wednesday is inside "dr" but has no lessons there -> a free day, not the template
  assert.equal(lessonsFor(d, new Date(2026, 11, 2)).length, 0)
})

test('school rule for averages: 4.50 is a 4, 4.51 is a 5', () => {
  assert.equal(levelOf(4.5), 4)
  assert.equal(levelOf(4.51), 5)
  assert.equal(levelOf(3.5), 3)
  assert.equal(levelOf(3.51), 4)
  const v = buildView({ ...data, a: [['Алгебра', 4.5], ['Физика', 4.51]] }, at(7, 0))
  assert.deepEqual(v.avgRows.map(r => r.cls), ['g4', 'g5'])
})

test('parseIncoming', () => {
  assert.equal(parseIncoming('nope'), null)
  assert.equal(parseIncoming({ t: 'sync' }), null)
  assert.equal(parseIncoming(JSON.stringify(data)).d[1].length, 2)
})

// ---- 1.6.0
import { lessonsAll, isTest, staleLabel, holidayLine, toggleHomework } from '../src/common/school.js'

test('bells from the phone: normal fixes times, shortened only on chosen dates', () => {
  const d = { ...data, bl: { n: [['08:00', '08:40'], ['08:50', '09:30']], s: [['08:00', '08:30'], ['08:40', '09:10']], sd: ['2026-12-02'] } }
  assert.deepEqual(lessonsAll(d, at(7, 0)).map(l => l.start), ['08:00', '08:50'])
  assert.deepEqual(lessonsAll(d, at(7, 0, 32)).map(l => l.end), ['08:30']) // Wed 2 Dec = shortened
})

test('tomorrow page: next school day with homework and tests', () => {
  const d = { ...data, h: [['История', '§9', '2026-12-02']], k: [['История', '2026-12-02']] }
  const v = buildView(d, at(15, 0))
  assert.equal(v.tomorrow.title, 'Ср, 2 декабря')
  assert.equal(v.tomorrow.line, '1 урок · 08:30–09:15')
  assert.deepEqual(v.tomorrow.rows.map(r => [r.subject, r.test, r.hw]), [['История', true, '§9']])
  assert.ok(isTest(d, 'История', new Date(2026, 11, 2)))
})

test('homework page: by day, ticked last, tapping toggles and makes a message for the phone', () => {
  const d = {
    ...data,
    h: [['Физика', '§5', '2026-11-30', 'd'], ['Алгебра', '№1', '2026-11-30'], ['История', '§9', '2026-12-02'], ['Химия', 'старое', '2026-11-20']],
  }
  const v = buildView(d, at(7, 0))
  assert.deepEqual(v.hwRows.map(r => [r.head, r.subject, r.done]), [['Сегодня', 'Алгебра', false], ['', 'Физика', true], ['Ср, 2', 'История', false]])
  assert.equal(v.hwTitle, 'сегодня: осталось 1 из 2')
  assert.deepEqual(toggleHomework(d, 'Алгебра', '2026-11-30', '№1'), { t: 'hw', s: 'Алгебра', d: '2026-11-30', x: '№1', v: 1 })
  assert.equal(buildView(d, at(7, 0)).hwTitle, 'сегодня: всё сделано')
  // the "next" card only shows open homework
  assert.equal(buildView(d, at(7, 0)).hero.hw, '')
})

test('stale diary, holidays, buzz 2 minutes before the bell', () => {
  const h = 3600000
  assert.equal(staleLabel(0, 10 * h), '')
  assert.equal(staleLabel(5 * h, 10 * h), '5 ч назад')
  const q = [['2026-09-01', '2026-10-24'], ['2026-11-05', '2026-12-27'], ['2027-01-12', '2027-03-20']]
  assert.equal(holidayLine(q, at(7, 0)), 'до каникул 28 дней')
  assert.equal(holidayLine(q, new Date(2027, 0, 9)), 'каникулы, ещё 3 дня')
  assert.equal(buildView(data, at(9, 13)).buzz, '2026-11-30 08:30')
  assert.equal(buildView(data, at(9, 10)).buzz, '')
})
