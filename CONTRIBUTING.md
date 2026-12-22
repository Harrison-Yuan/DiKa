# Как участвовать

DiKa делает один человек в свободное время. Прочитайте это до того, как писать код, чтобы ваша работа не пропала.

## Что берём

DiKa - спутник машины BYD. В проект идут три вещи:

- данные машины: расход, батарея, поездки, зарядки;
- управление машиной: автоматизация, голос;
- вывод на штатные экраны: приборка, лобовое стекло, разделение экрана.

Не берём внешние сервисы, свои плееры, встраивание чужих приложений и починку штатных приложений магнитолы. Системные функции магнитолы чиним только в одном случае: без них не работает сам DiKa (восстановление ADB). Остальное, например точку доступа Wi-Fi, не берём.

Функции под одного человека или одну комплектацию тоже не берём, даже если правка небольшая.

## Новая функция

Сначала issue «Предложение фичи». PR делайте после ответа, что функцию берём.

## Исправление ошибки

Можно сразу PR. Приложите лог (Настройки, «Сервис и данные», «Запись логов») и напишите, на какой машине и прошивке проверяли.

## Что проверяется в PR

- Проходят тесты, lint и detekt, их же гоняет CI: `./gradlew :app:testDebugUnitTest :app:lintDebug :app:detekt`.
- Правка не меняет поведение там, где всё уже работает.
- Нет переключателей под одну модель или прошивку: приложение одно для всех машин и подстраивается само.
- Новая команда записи в машину сначала обсуждается в issue: приложение пишет в машину только разрешённые команды, и каждую новую разрешает автор проекта.

## Языки / Languages（本 fork 的维护规则）

**中文**

这个 fork 只服务中国车主，所以**用户可见的文案只维护中文和英语**。界面语言在设置里也只有这两项可选，
`values-be`、`values-es`、`values-pl`、`values-pt` 四个资源目录已经删除。

- 新增界面字符串：写进默认的 `app/src/main/res/values/strings.xml`（用英文写）和 `values-zh/strings.xml`（中文）。
  `values/` 里已有的俄语文案冻结，只在没被英文或中文覆盖的旧 key 上出现。语音短语表、提示语等同理。
- 助手的**语音**语言（`VoiceLanguage`，十二种）和界面语言是两套独立设置，不受上面的收缩影响。
- 为此在 `app/build.gradle.kts` 的 lint 里关掉了 `MissingTranslation`。`MissingDefaultResource` 仍然生效，
  所以**新 key 必须存在于默认 `values/`**，只写 `values-zh` 会让构建失败。
- 更新日志只写 `CHANGELOG.zh.md` 与 `CHANGELOG.en.md`；`CHANGELOG.md`（俄语）是冻结的上游历史。
- 三份 README 和内置指南（中 / 英 / 俄）都保留：删除俄语并不会省下什么（语音模型是运行时下载的），
  却会让每次 upstream 合并都变成冲突。但保留的是**文档与资源文件**，不是境外服务：Yandex Navigator、Yandex Maps、
  2GIS、Waze 的深链和导航选择器、OSM 瓦片选项、ABRP、Alice 桥接、Exa 搜索、fal.ai / replicate 通道和打赏入口都已从应用里删除，
  导航只剩高德系。留在应用里的是三语资源文件、助手的十二种语音语言和与地区无关的通用能力。
  中国区默认值集中写在 `app/src/main/kotlin/com/dika/app/Region.kt`。

**English**

This fork serves owners of Chinese-market BYDs, so user-visible text is maintained in **Chinese and English only** —
the interface language picker offers those two, and `values-be/es/pl/pt` were deleted. Add a new string to the default
`values/strings.xml` (in English) and to `values-zh/strings.xml`; the inherited Russian texts in `values/` are frozen.
`MissingTranslation` is disabled in `app/build.gradle.kts` for that reason, while `MissingDefaultResource` still
requires every new key to exist in the default folder. Release notes go to `CHANGELOG.zh.md` and `CHANGELOG.en.md` —
`CHANGELOG.md` (Russian) is frozen upstream history. The three READMEs and the bundled guides stay, because removing
Russian saves nothing and turns every upstream merge into a conflict. What stays is the documentation and the resource
folders, not the foreign services: the Yandex Navigator / Yandex Maps / 2GIS / Waze deep links and the navigator picker,
the OSM tile choice, ABRP, the Alice bridge, Exa search, the fal.ai and replicate TTS relays and the donation entry are
out of the app, and routes go to the AMap family only. What the app keeps is the three resource folders, the assistant's
twelve spoken languages, and everything not tied to a region.
