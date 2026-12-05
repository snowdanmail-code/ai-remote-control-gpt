# AI Remote Control GPT (Android)
Актуальная ветка: `feature/code102-operator-console`.
Последний опубликованный контрольный APK: CODE 114 SORT FIX, исходное дерево
964e7fae4c35061bd362ece13bd10332aa572928. Новые изменения после этого дерева
не считаются частью установленного APK до успешной сборки и сверки хеша.

- [Архитектура и аудит](ARCHITECTURE.md)
- [Журнал изменений](CHANGELOG.md)
- [Контроль версии](VERSION)
- [Архив исторических материалов](archive/)
- `android/` — исходники приложения, `tools/` — скрипты и проверки,
  `examples/` — примеры.
- `.github/`, `tests/`, `docs/`, `evidence/` и
  `SOURCE_CHECKPOINT_T042.txt` сохранены: инфраструктура CI,
  тестовые материалы, документация и контрольный файл release-процедуры.
  `CURRENT_VERSION.txt` — историческая совместимость со скриптами,
  а не источник номера подписанного кандидата.

Сборка: существующий workflow `.github/workflows/t042-unit-validation.yml`.
Отчёт APK должен содержать Git SHA, SHA-256, package/version/signing certificate.
Проверки исходников: `python3 -m unittest discover -s tools -p 'test_*.py' -v`;
`bash tools/run_jvm_tests.sh`; в android — `gradle --no-daemon :app:testDebugUnitTest :app:compileDebugAndroidTestKotlin`.
Успех unit/instrumentation в изолированном стенде не доказывает работу внешнего приложения.

Статусы: DONE / PARTIAL / MISSING — реализация; PASS / FAIL / NOT_RUN / UNKNOWN — результаты проверки.
