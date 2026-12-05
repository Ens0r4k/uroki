# Уроки — расписание и оценки на телефоне, в виджете и на Mi Band 10

- `phone-app/` — Android-приложение (Kotlin): расписание, оценки, «Моя школа», виджеты, связь с часами через Notify for Xiaomi.
- `band-app/` — приложение для Xiaomi Smart Band 10 (Vela JS, `.rpk`).
- `keys/` — ключи подписи (НЕ в git, хранить копию отдельно).

Сборка телефона: `cd phone-app && ./gradlew testDebugUnitTest assembleRelease` (JDK 21, Android SDK 35).
Сборка часов: `cd band-app && npm test && npm run build`.

Готовые файлы для установки — в `ready/` (не в git): `Uroki-phone-X.Y.Z.apk`, `Uroki-band-X.Y.Z.rpk`.
Резервная копия данных делается в самом приложении: ⚙ → «Сохранить резервную копию».
