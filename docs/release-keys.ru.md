# Ключи для релизов Telvy: пошаговая инструкция

Для владельца ключей. Нормативная часть: [spec packaging](specs/packaging.md) §3.2, §3.5, §7 и
[docs/updates.md](updates.md). Нужны **два разных** ключа:

| Ключ | Чем подписывает | Файл | Что потерять нельзя |
|---|---|---|---|
| Keystore релизной подписи APK | APK `full` (`tv.telvy`) | `~/Workspace/Keystores/telvy-release.p12` | Без него ни одно обновление APK больше не установится поверх: всем придётся удалить приложение и поставить заново |
| Ключ Ed25519 для обновлений | `telvy-update.json` (манифест обновления) | `~/Workspace/Keystores/telvy-update.key` | Без него приложения не примут новый манифест; нужна ротация ключа ([updates.md](updates.md) §6–§7) |

Общие правила:

- Приватные ключи и пароли **никогда** не попадают в репозиторий, в чат, в логи, в облако, в скриншоты. Не
  передавайте их ни агенту, ни кому-либо ещё. Агенту нужны только **публичные** значения из шага 5.
- Пароли не пишите в командной строке аргументами (`-storepass …`): они попадут в историю shell. Все команды ниже
  спрашивают пароль интерактивно.
- Нужен JDK 21 (`keytool` из него) и выполненный `git pull` в рабочей копии Telvy.

## 1. Папка для ключей

```sh
mkdir -p ~/Workspace/Keystores
chmod 700 ~/Workspace/Keystores
```

Папка не должна синхронизироваться с iCloud/Dropbox и т. п. и не должна лежать внутри репозитория (сборка такой
keystore откажется использовать).

## 2. Keystore для подписи APK

```sh
keytool -genkeypair -v \
  -storetype PKCS12 \
  -keystore ~/Workspace/Keystores/telvy-release.p12 \
  -alias telvy \
  -keyalg RSA -keysize 4096 \
  -validity 10000 \
  -dname "CN=Telvy"
chmod 600 ~/Workspace/Keystores/telvy-release.p12
```

- `keytool` дважды спросит пароль хранилища. Придумайте длинный случайный пароль (≥ 20 символов из генератора).
- В формате PKCS12 пароль ключа совпадает с паролем хранилища: отдельно его не спрашивают, и в настройках сборки
  `keyPassword` = `storePassword`.
- `-validity 10000` — около 27 лет. Сертификат после релиза менять нельзя: обновления проверяют, что новый APK
  подписан тем же сертификатом.

Сохраните пароль в связке ключей macOS (команда спросит его; в историю он не попадёт):

```sh
security add-generic-password -a "$USER" -s telvy-release-keystore -w
```

Отпечаток сертификата (это **публичное** значение, оно понадобится в шаге 5):

```sh
keytool -list -v -storetype PKCS12 -keystore ~/Workspace/Keystores/telvy-release.p12 -alias telvy \
  | grep 'SHA256:' | sed 's/.*SHA256: //; s/://g' | tr 'A-F' 'a-f'
```

Получится 64 шестнадцатеричных символа. Это тот же SHA-256 сертификата, который потом покажет
`apksigner verify --print-certs` для подписанного APK.

## 3. Ключ Ed25519 для подписи обновлений

Соберите утилиту (в рабочей копии Telvy, с JDK 21):

```sh
./gradlew :tools:update-signer:installDist
```

Создайте ключ. Запускайте установленный скрипт в обычном терминале (через `./gradlew …:run` пароль ввести нельзя):

```sh
tools/update-signer/build/install/update-signer/bin/update-signer keygen \
  --out ~/Workspace/Keystores/telvy-update.key
```

- Пароль спросят дважды. Требования из [updates.md](updates.md) §3: не меньше шести случайных слов Diceware или
  ≥ 20 случайных символов; уникальный; **не хранить в цифровом виде** (ни в связке ключей, ни в файле) — только на
  бумаге и/или в памяти. Это отличие от пароля keystore: этот пароль вводится руками один раз на релиз.
- Утилита сама создаёт файл с правами `rw-------`, не перезаписывает существующий и выводит **публичный ключ
  (Base64)** и его **отпечаток SHA-256**. Их можно вывести снова:
  `…/bin/update-signer pubkey --key ~/Workspace/Keystores/telvy-update.key`.
- Запишите отпечаток на бумагу: при каждой подписи релиза утилита печатает отпечаток, и его надо сверять.

Отступление от [updates.md](updates.md) §2: там ключ хранится на машине без сети. Для 0.1.0 по вашему решению он
лежит в `~/Workspace/Keystores` на рабочем Mac (spec packaging §7, решение 2; [updates.md](updates.md) §2). Файл зашифрован (Argon2id +
AES-256-GCM), но вредоносная программа на этом Mac могла бы перехватить пароль во время подписи — поэтому
пароль не храните в цифровом виде и не вводите его нигде, кроме `update-signer sign`.

## 4. Резервные копии

- Скопируйте **оба** файла (`telvy-release.p12`, `telvy-update.key`) на две флешки с шифрованием (например,
  APFS Encrypted), храните их в разных местах. Проверьте копии: `keytool -list -storetype PKCS12 -keystore
  /Volumes/<флешка>/telvy-release.p12` и `update-signer pubkey --key /Volumes/<флешка>/telvy-update.key` (отпечаток
  совпадает с бумагой).
- Пароль keystore храните отдельно от флешек (например, в менеджере паролей без доступа агента); пароль ключа
  Ed25519 — на бумаге в отдельном запечатанном конверте.

## 5. Что передать агенту (только публичное)

Отправьте в чат три значения — они не секретны:

1. публичный ключ Ed25519 (Base64, из `keygen`/`pubkey`);
2. отпечаток SHA-256 этого публичного ключа;
3. SHA-256 сертификата APK (64 hex из шага 2).

Агент сделает PR: ключ — в `UpdateTrust.PUBLIC_KEYS`, сертификат — в `tools/release/apk-signer-sha256.txt`.
При ревью сверьте отпечаток в PR с бумажной записью.

## 6. Как сборка получает keystore

Ничего не коммитится. Рекомендуемый способ — переменные окружения прямо в команде, пароль из связки ключей
(так он не попадает ни в файлы, ни в историю, ни в логи):

```sh
TELVY_RELEASE_STORE_FILE="$HOME/Workspace/Keystores/telvy-release.p12" \
TELVY_RELEASE_KEY_ALIAS=telvy \
TELVY_RELEASE_STORE_PASSWORD="$(security find-generic-password -a "$USER" -s telvy-release-keystore -w)" \
TELVY_RELEASE_KEY_PASSWORD="$(security find-generic-password -a "$USER" -s telvy-release-keystore -w)" \
tools/release/build.sh 0.1.0
```

Учтите: при такой передаче пароль на всё время сборки остаётся в окружении процесса Gradle (и его дочерних
процессов), где его может прочитать другой процесс того же пользователя. Поэтому `build.sh` запускает Gradle с
`--no-daemon`: после окончания сборки процесс завершается, и пароля нигде не остаётся. Не запускайте в это время
посторонние программы и не экспортируйте эти переменные в профиль оболочки (`export` в `~/.zshrc`).

Запасной вариант — `local.properties` в корне репозитория (он в `.gitignore`), после чего `chmod 600
local.properties`:

```properties
telvy.release.storeFile=/Users/<you>/Workspace/Keystores/telvy-release.p12
telvy.release.storePassword=<пароль>
telvy.release.keyAlias=telvy
telvy.release.keyPassword=<тот же пароль>
```

Нужны все четыре значения сразу. Если указаны не все, или keystore лежит внутри репозитория, сборка остановится
с ошибкой, в которой есть только имя параметра, без значения. Если не указано ни одного, релизный APK собирается
неподписанным (так работает `prePr`).

## 7. Переход с debug-сборки `foss` на релизную `full` (TV и телефон)

Сейчас у вас стоит `foss` debug: пакет `tv.telvy.foss`, подпись debug-ключом. Релиз — другой пакет (`tv.telvy`) с
другой подписью:

- Удалять `foss` **не обязательно**: это разные приложения, и они ставятся рядом (в лаунчере будет два Telvy).
- Данные **не переносятся**: в новом приложении заново входите в аккаунт (код на TV), локальная история и
  настройки начинаются с нуля. Настройки можно перенести: в старом приложении Настройки › Резервная копия ›
  «Экспортировать настройки» (с паролем), в новом — «Импортировать настройки». Аккаунты, токены и история в файл не
  попадают, вход всё равно нужен.
- Если когда-то ставили `full` **debug** (тоже пакет `tv.telvy`), релиз поверх не встанет («Приложение не
  установлено» из-за другой подписи): сначала удалите его (Настройки Android › Приложения › Telvy › Удалить), данные
  этой сборки пропадут.
- Дальше `full` обновляется сам: при появлении новой версии — баннер или «Проверить обновления» в настройках.

Установка без adb (APK берётся со страницы релиза
`https://github.com/vlad-dexcom/Telvy/releases/tag/v0.1.0`):

- **TV, через Downloader** (AFTVnews, есть в Google Play на TV): введите прямую ссылку
  `https://github.com/vlad-dexcom/Telvy/releases/download/v0.1.0/telvy-0.1.0.apk`, после загрузки — «Установить».
- **TV, через Send Files to TV** (приложение на телефоне и на TV): скачайте APK на телефон, отправьте на TV,
  откройте файл на TV.
- **TV, через USB-флешку**: скопируйте APK, откройте его файловым менеджером на TV (например, «Файлы» или X-plore).
- **Телефон**: откройте ссылку на APK в браузере, скачайте, нажмите на загруженный файл.

Разрешение «Установка неизвестных приложений» даётся **тому приложению, которым открываете APK** (Downloader,
Send Files to TV, файловый менеджер, браузер): при первой попытке Android сам предложит перейти в настройки; вручную
— Настройки › Приложения › Специальный доступ › Установка неизвестных приложений › <приложение> › Разрешить (на
Google TV: Настройки › Конфиденциальность › Безопасность и ограничения › Неизвестные источники). После установки
разрешение можно снять. Для самообновления Telvy один раз попросит такое же разрешение для себя.

Проверка файла (по желанию): `shasum -a 256 telvy-0.1.0.apk` и сравнить со строкой в `SHA256SUMS` из релиза.

## 8. Первый запуск DMG на macOS (без нотаризации)

У проекта нет аккаунта Apple Developer, поэтому macOS при первом запуске скачанного приложения скажет, что не может
проверить разработчика.

1. Откройте `Telvy-0.1.0-arm64.dmg` (только Apple Silicon), перетащите Telvy в «Программы».
2. Запустите Telvy; в окне предупреждения нажмите «Готово» (не «Переместить в корзину»).
3. Системные настройки › Конфиденциальность и безопасность › внизу «Telvy заблокировано…» › **«Всё равно открыть»**
   (macOS 15 и новее; щелчок правой кнопкой › «Открыть» там больше не помогает), подтвердите паролем/Touch ID.
4. Дальше приложение запускается как обычно. Обновления, скачанные самим Telvy, этого шага не требуют.

Перед этим можно проверить файл: `shasum -a 256 ~/Downloads/Telvy-0.1.0-arm64.dmg` и сравнить с `SHA256SUMS`.

## 9. Ключи в GitHub Actions (релизный CI)

Нормативная часть: [spec release-ci](specs/release-ci.md) §4–§5 и приложение A. С этого момента релизы собирает и
подписывает workflow `release.yml` (см. [release.md](release.md)). Поэтому оба ключа становятся секретами
защищённого окружения `release`: существующий ключ обновлений `telvy-update.key` (решение 1, вариант A) и keystore
APK.

**Остаточный риск (вы его приняли).** Главная защита обновлений теперь — аккаунт `vlad-dexcom`. Кто получит
контроль над ним (или над токеном, которым можно запустить и одобрить `release.yml`), сможет подписать и
опубликовать обновление, которое примут все установленные приложения, и на Android (keystore лежит в том же
окружении), и на macOS. Офлайн-ключа для восстановления не остаётся. После компрометации приложения защищены только
тогда, когда установят релиз, подписанный старым ключом и встраивающий новый (§4.5 спеки). Пароль ключа обновлений
больше не хранится «только на бумаге»: он теперь есть и в секрете GitHub.

Всё делается на вашем Mac. Значения ключей и паролей никогда не печатаются в терминал и не попадают в историю
оболочки: файлы передаются через `base64 … |`, пароли — через `security … |` или скрытый ввод `gh`. Агенту ничего из
этого не передавайте. Команды `gh api` ниже проверены на одноразовом репозитории репетиции.

**0. Подготовка.** Выполните `gh auth login` (ваш аккаунт `vlad-dexcom`). Включите на аккаунте 2FA с passkey или
аппаратным ключом (не SMS). Удалите лишние Personal Access Tokens со scope `repo`/`workflow` (Settings → Developer
settings) и проверьте авторизованные приложения (Settings → Applications).

```sh
REPO=vlad-dexcom/Telvy
ME_ID="$(gh api users/vlad-dexcom --jq .id)"
```

**1. Окружение `release`.** Нужно:
- обязательный ревьюер — `vlad-dexcom`;
- "Prevent self-review" **выключен** (вы и запускаете, и одобряете);
- "Allow administrators to bypass" **выключен**;
- деплой только с тегов `v*`.

```sh
printf '%s' '{"wait_timer": 0, "prevent_self_review": false, "can_admins_bypass": false,
  "reviewers": [{"type": "User", "id": ME_ID}],
  "deployment_branch_policy": {"protected_branches": false, "custom_branch_policies": true}}' \
  | sed "s/ME_ID/$ME_ID/" | gh api -X PUT "repos/$REPO/environments/release" --input -
gh api -X POST "repos/$REPO/environments/release/deployment-branch-policies" -f name='v*' -f type=tag
```

То же в UI: Settings → Environments → New environment → `release`. Дальше:
- Required reviewers: `vlad-dexcom`;
- снять флажок "Allow administrators to bypass configured protection rules";
- Deployment branches and tags → "Selected branches and tags" → Add rule → тип **Tag**, шаблон `v*`.

**2. Настройки Actions.** Нужно:
- разрешены только actions от GitHub, с обязательным пиннингом по полному SHA;
- токен по умолчанию только на чтение;
- Actions не создают и не одобряют PR;
- workflow из форков запускаются только после одобрения.

```sh
gh api -X PUT "repos/$REPO/actions/permissions" -F enabled=true -f allowed_actions=selected -F sha_pinning_required=true
printf '%s' '{"github_owned_allowed": true, "verified_allowed": false, "patterns_allowed": []}' \
  | gh api -X PUT "repos/$REPO/actions/permissions/selected-actions" --input -
gh api -X PUT "repos/$REPO/actions/permissions/workflow" -f default_workflow_permissions=read -F can_approve_pull_request_reviews=false
gh api -X PUT "repos/$REPO/actions/permissions/fork-pr-contributor-approval" -f approval_policy=all_external_contributors
```

То же в UI: Settings → Actions → General.
- Actions permissions: "Allow vlad-dexcom, and select non-vlad-dexcom, actions and reusable workflows" → только
  "Allow actions created by GitHub"; включить "Require actions to be pinned to a full-length commit SHA".
- Fork pull request workflows: "Require approval for all external contributors".
- Workflow permissions: "Read repository contents and packages permissions"; флажок "Allow GitHub Actions to create
  and approve pull requests" выключен.

**3. Защита тегов.** Создавать, менять и удалять теги `v*` может только администратор репозитория, то есть вы.

```sh
printf '%s' '{"name": "release tags v*", "target": "tag", "enforcement": "active",
  "conditions": {"ref_name": {"include": ["refs/tags/v*"], "exclude": []}},
  "rules": [{"type": "creation"}, {"type": "update"}, {"type": "deletion"}],
  "bypass_actors": [{"actor_id": 5, "actor_type": "RepositoryRole", "bypass_mode": "always"}]}' \
  | gh api -X POST "repos/$REPO/rulesets" --input -
```

То же в UI: Settings → Rules → Rulesets → New ruleset → New tag ruleset.
- Target: `v*` (`refs/tags/v*`).
- Включить Restrict creations, Restrict updates, Restrict deletions.
- Bypass list: Repository admin.
- Enforcement: Active.

При `git push` тега git напечатает "Bypassed rule violations … Cannot create ref due to creations being restricted".
Это нормально: правило обошёл администратор, и тег создан.

**4. Keystore APK.**

```sh
base64 -i ~/Workspace/Keystores/telvy-release.p12 \
  | gh secret set TELVY_RELEASE_KEYSTORE_B64 --env release --repo "$REPO"
security find-generic-password -a "$USER" -s telvy-release-keystore -w | tr -d '\n' \
  | gh secret set TELVY_RELEASE_STORE_PASSWORD --env release --repo "$REPO"
```

**5. Ключ обновлений** (существующий `telvy-update.key`):

```sh
base64 -i ~/Workspace/Keystores/telvy-update.key \
  | gh secret set TELVY_UPDATE_KEY_B64 --env release --repo "$REPO"
gh secret set TELVY_UPDATE_KEY_PASSPHRASE --env release --repo "$REPO"
# gh спросит значение скрытым вводом: введите пароль ключа (с бумаги) и нажмите Enter
```

- Офлайн-копии файла ключа на флешках и бумажную запись отпечатка оставьте как есть (§4). Они нужны, чтобы
  восстановиться, если доступ к GitHub будет потерян или секреты удалены.
- Никому не давайте права записи в репозиторий.
- Никогда не перезапускайте `release.yml` с отладкой ("Re-run jobs" → "Enable debug logging"): логи публичного
  репозитория видны всем.

**6. Проверка** (печатаются только имена и настройки):

```sh
gh secret list --env release --repo "$REPO"   # четыре имени
gh secret list --repo "$REPO"                 # пусто: никаких секретов уровня репозитория
gh api "repos/$REPO/environments/release" \
  --jq '{can_admins_bypass, rules: [.protection_rules[] | {type, reviewers: [.reviewers[]?.reviewer.login]}]}'
gh api "repos/$REPO/environments/release/deployment-branch-policies" --jq '.branch_policies[] | {name, type}'
gh api "repos/$REPO/actions/permissions"
gh api "repos/$REPO/rulesets" --jq '.[] | {name, target, enforcement}'
```

Dependabot для `github-actions` включается файлом `.github/dependabot.yml` из репозитория, отдельно настраивать его
не нужно. Раз в неделю он предлагает PR с новыми SHA, и вы ревьюите их как обычные PR (с `prePr`).

**7. Если что-то утекло или вызывает подозрение**: сразу удалите секреты (`gh secret delete <ИМЯ> --env release
--repo "$REPO"` для всех четырёх) и напишите агенту. Дальше — по §4.5 спеки (ротация через офлайн-копию ключа).

**Релиз** (после мержа релизного PR):
1. Создайте и отправьте тег: `git tag -a v<x.y.z> -m "Telvy <x.y.z>" && git push origin v<x.y.z>`.
2. Запустите пробный прогон: `gh workflow run release.yml --repo "$REPO" --ref v<x.y.z> -f dry_run=true`.
3. Во вкладке Actions откройте запуск и проверьте, что тег и коммит верные, а сборки зелёные. Затем нажмите
   "Review deployments" → Approve.
4. После зелёного пробного прогона повторите шаги 2–3 с `-f dry_run=false`.
