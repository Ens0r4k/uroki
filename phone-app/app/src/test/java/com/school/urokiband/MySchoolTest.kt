package com.school.urokiband

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate

class MySchoolTest {
    // Shape taken from OpenSchool-Bridge test fixtures (datamart response).
    private val resp = JSONArray(
        """
        [
          {"obj_type":"student_lessons","interval_id":"492026","data":[
            {"lesson_id":"l1","subject_name":"Алгебра","start_datetime":"2026-11-30 08:30:00.0","end_datetime":"2026-11-30 09:15:00.0","room":"301"},
            {"lesson_id":"l2","subject_name":"Физика","start_datetime":"2026-11-30 09:25:00.0","end_datetime":"2026-11-30 10:10:00.0","room":"-"},
            {"lesson_id":"l3","subject_name":"История","start_datetime":"2026-12-02 08:30:00.0","end_datetime":"2026-12-02 09:15:00.0","room":"12"}
          ]},
          {"obj_type":"student_lessons","interval_id":"502026","data":[
            {"lesson_id":"l4","subject_name":"Химия","start_datetime":"2026-12-07 08:30:00.0","end_datetime":"2026-12-07 09:15:00.0","room":"5"},
            {"lesson_id":"l3","subject_name":"История","start_datetime":"2026-12-02 08:30:00.0","end_datetime":"2026-12-02 09:15:00.0","room":"12"}
          ]},
          {"obj_type":"student_marks","interval_id":"492026","data":[
            {"marks_id":"m1","subject_name":"Алгебра","mark_value1":"5","mark_value2":null,"mark_date":"2026-11-30"},
            {"marks_id":"m2","subject_name":"Математика","mark_value1":"3","mark_value2":"2","mark_date":"2026-11-28"}
          ]},
          {"obj_type":"student_marks","interval_id":"482026","data":[
            {"marks_id":"m1","subject_name":"Алгебра","mark_value1":"5","mark_date":"2026-11-30"},
            {"marks_id":"m3","subject_name":"Физика","mark_value1":"4","mark_value2":"","mark_date":"2026-11-20"}
          ]}
        ]
        """.trimIndent()
    )

    @Test fun weekdayTemplateUsesNearestUpcomingDate() {
        // Today is Tuesday 1 Dec: Monday's next date is 7 Dec (Химия), not the past 30 Nov.
        val f = MySchool.parseDatamart(resp, LocalDate.of(2026, 12, 1))
        assertEquals(listOf("Химия"), f.days[1]!!.map { it.subject })
        assertEquals(listOf(Lesson("История", "12", "08:30", "09:15")), f.days[3])
        assertEquals(null, f.days[2])
    }

    @Test fun pastDateIsUsedWhenNoUpcomingOne() {
        // Today Sunday 6 Dec: Wednesday only has 2 Dec -> fall back to it.
        val f = MySchool.parseDatamart(resp, LocalDate.of(2026, 12, 6))
        assertEquals("История", f.days[3]!!.single().subject)
    }

    @Test fun roomDashMeansNoRoomAndLessonsAreSorted() {
        val f = MySchool.parseDatamart(resp, LocalDate.of(2026, 11, 30))
        assertEquals(listOf("Алгебра", "Физика"), f.days[1]!!.map { it.subject })
        assertEquals("", f.days[1]!![1].room)
    }

    @Test fun marksAreDedupedAndDoubleMarksSplit() {
        val f = MySchool.parseDatamart(resp, LocalDate.of(2026, 12, 1))
        assertEquals(
            listOf(
                Grade("Алгебра", "5", "2026-11-30"),
                Grade("Математика", "3", "2026-11-28"),
                Grade("Математика", "2", "2026-11-28"),
                Grade("Физика", "4", "2026-11-20"),
            ),
            f.grades,
        )
    }

    @Test fun weekIntervalIsIsoWeekThenYearWithoutPadding() {
        assertEquals("492026", MySchool.interval(LocalDate.of(2026, 12, 2)))
        assertEquals("52026", MySchool.interval(LocalDate.of(2026, 1, 28)))
    }
}

class MySchoolFormatsTest {
    private fun lessons(item: String) = JSONArray("""[{"obj_type":"student_lessons","interval_id":"492026","data":[$item]}]""")

    @Test fun isoWithOffset() {
        val f = MySchool.parseDatamart(lessons("""{"subject_name":"Химия","start_datetime":"2026-12-03T08:30:00","end_datetime":"2026-12-03T09:15:00","room":"5"}"""), LocalDate.of(2026, 12, 1))
        assertEquals(listOf(Lesson("Химия", "5", "08:30", "09:15")), f.days[4])
    }

    @Test fun separateDateAndTimeAndOtherNames() {
        val f = MySchool.parseDatamart(lessons("""{"subject":"Биология","lesson_date":"2026-12-03","start_time":"10:20","end_time":"11:05","cabinet":"12"}"""), LocalDate.of(2026, 12, 1))
        assertEquals(listOf(Lesson("Биология", "12", "10:20", "11:05")), f.days[4])
    }

    @Test fun missingEndMeans45Minutes() {
        val f = MySchool.parseDatamart(lessons("""{"subject_name":"ИЗО","start_datetime":"2026-12-03 12:10:00.0"}"""), LocalDate.of(2026, 12, 1))
        assertEquals("12:55", f.days[4]!!.single().end)
    }

    @Test fun reportHasShapeButNoPeople() {
        val f = MySchool.parseDatamart(lessons("""{"subject_name":"Физика","firstname":"Иван","lastname":"Петров","start_datetime":"x","end_datetime":"y","room":"214","comment":"секрет"}"""), LocalDate.of(2026, 12, 1))
        assertEquals(0, f.days.size)
        val r = f.report
        assert(r.contains("student_lessons 492026: 1")) { r }
        assert(r.contains("пропущено: 1")) { r }
        assert(r.contains("start_datetime=x")) { r }
        assert(!r.contains("Иван") && !r.contains("Петров") && !r.contains("секрет")) { r }
    }
}

class MySchoolMarksTest {
    private fun marks(vararg items: String) =
        JSONArray("""[{"obj_type":"student_marks","interval_id":"492026","data":[${items.joinToString(",")}]}]""")
    private val today = LocalDate.of(2026, 12, 3)

    @Test fun twoMarksSameDayBothKeptEvenWithSameId() {
        val f = MySchool.parseDatamart(marks(
            """{"marks_id":"77","subject_name":"Физика","mark_value1":"2","mark_date":"2026-12-03"}""",
            """{"marks_id":"77","subject_name":"Алгебра","mark_value1":"5","mark_date":"2026-12-03"}""",
        ), today)
        assertEquals(listOf("2", "5"), f.grades.map { it.value }.sorted())
    }

    @Test fun sameMarkInTwoWeeksIsCountedOnce() {
        val m = """{"marks_id":"9","subject_name":"Физика","mark_value1":"5","mark_date":"2026-12-03"}"""
        val resp = JSONArray("""[{"obj_type":"student_marks","data":[$m]},{"obj_type":"student_marks","data":[$m]}]""")
        assertEquals(1, MySchool.parseDatamart(resp, today).grades.size)
    }

    @Test fun otherValueFieldsAndRussianDates() {
        val f = MySchool.parseDatamart(marks(
            """{"subject_name":"Химия","value":"5","date":"03.12.2026"}""",
            """{"subject":"ИЗО","mark":"4","mark_date":"2026-12-02 00:00:00"}""",
        ), today)
        assertEquals(listOf(Grade("Химия", "5", "2026-12-03"), Grade("ИЗО", "4", "2026-12-02")), f.grades)
    }

    @Test fun reportListsTheWeekAndSkippedMarks() {
        val f = MySchool.parseDatamart(marks(
            """{"subject_name":"Физика","mark_value1":"2","mark_date":"2026-12-03"}""",
            """{"subject_name":"Алгебра","mark_value1":null,"mark_date":"2026-12-03","weight":"2"}""",
        ), today)
        assert(f.report.contains("оценки за 7 дней: 03.12 Физи 2")) { f.report }
        assert(f.report.contains("пропущено оценок: 1")) { f.report }
        val line = f.report.lines().first { it.startsWith("пропущенная оценка: поля: ") }
        assert(listOf("subject_name", "mark_value1", "mark_date", "weight").all { it in line }) { f.report }
    }

    @Test
    fun failedResponseIsDescribedWithoutPersonalData() {
        val html = MySchool.describeResponse("POST", "/api/myschool/v1/datamart?x=1", 403, "text/html; charset=utf-8", null,
            "<html><head><title>Доступ запрещён</title></head><body>Иванов Иван</body></html>")
        assert(html.startsWith("POST /api/myschool/v1/datamart: HTTP 403, text/html; HTML ")) { html }
        assert("«Доступ запрещён»" in html && "Иванов" !in html) { html }

        val redirect = MySchool.describeResponse("GET", "/api/x", 302, null, "https://esia.gosuslugi.ru/login/?token=secret", "")
        assertEquals("GET /api/x: HTTP 302, без типа, ведёт на esia.gosuslugi.ru/login/; тело пустое", redirect)

        val json = MySchool.summarizeBody("""{"code":"ACCESS_DENIED","message":"Нет доступа","student":{"name":"Иван"},"fio":"Иванов"}""")
        assertEquals("JSON-объект, поля: code, fio, message, student; code=ACCESS_DENIED; message=Нет доступа", json)
        assertEquals("JSON-список, 2 шт.", MySchool.summarizeBody("[1,2]"))
    }

    @Test
    fun studentShapeHasKeysOnly() {
        val s = MySchool.shapeOf(JSONArray("""[{"student_id":"123","fio":"Иванов Иван"}]"""))
        assertEquals("1 шт.; поля: fio, student_id", s)
    }

    @Test
    fun parentFlagsAreShownButNotNames() {
        val s = MySchool.shapeOf(JSONArray("""[{"student_id":"123","student_first_name":"Иван","trusted":false,"disabled":false},
            {"student_id":"456","trusted":true,"disabled":true}]"""))
        assertEquals("2 шт.; поля: disabled, student_first_name, student_id, trusted; флаги: disabled=false, trusted=false | disabled=true, trusted=true", s)
    }

    @Test
    fun rolesAreTriedBestGuessFirst() {
        assertEquals(listOf("student", "parent"), MySchool.rolesToTry(null, null))
        assertEquals(listOf("parent", "student"), MySchool.rolesToTry("parent", null))
        assertEquals(listOf("student", "legal_representative", "parent"), MySchool.rolesToTry("student", "legal_representative"))
        assertEquals(listOf("student", "parent"), MySchool.rolesToTry("bad role!", "12"))
    }

    @Test
    fun diaryPageRequestsAreRecordedWithoutIdsOrTokens() {
        val u = java.net.URI("https://www.gosuslugi.ru/api/myschool/v2/auth/student?role=parent&student_id=1234567&x=abc")
        assert(WebCapture.isDiaryApi(u))
        assert(!WebCapture.isDiaryApi(java.net.URI("https://www.gosuslugi.ru/api/lk/v1/feeds")))
        assert(!WebCapture.isDiaryApi(java.net.URI("https://evil.example/api/myschool/x")))
        val line = WebCapture.describe("GET", u, mapOf(
            "Accept" to "application/json", "Cookie" to "acc_t=abc", "X-Role" to "parent",
            "X-Token" to "eyJhbGciOi12345", "User-Agent" to "Mozilla", "sec-ch-ua" to "x",
        ))
        assertEquals("GET /api/myschool/v2/auth/student?role=parent&student_id&x=abc | заголовки: accept=application/json, cookie, x-role=parent, x-token", line)
        val ids = WebCapture.describe("POST", java.net.URI("https://www.gosuslugi.ru/api/myschool/v1/students/1234567/datamart"), emptyMap())
        assertEquals("POST /api/myschool/v1/students/#/datamart | заголовки: нет", ids)
    }

    @Test
    fun theChildWithAnOpenDiaryIsTriedFirst() {
        // issue #1: a parent's two children, the diary is open only for the second
        val kids = JSONArray("""[
            {"student_id":"a","disabled":false,"permission_mark":false,"trusted":true},
            {"student_id":"b","disabled":false,"permission_mark":true,"student_region_active":true,"trusted":true}]""")
        assertEquals(listOf(1, 0), MySchool.candidates(kids, null))
        // the one that gave data last time stays first
        assertEquals(listOf(0, 1), MySchool.candidates(kids, "a"))
        // switched off, inactive region and no id go last or away
        val more = JSONArray("""[
            {"student_id":"c","disabled":true,"permission_mark":true},
            {"student_id":"d","permission_mark":true,"student_region_active":false},
            {"student_id":""},
            {"student_id":"e","permission_mark":true}]""")
        assertEquals(listOf(3, 1, 0), MySchool.candidates(more, null))
    }
}
