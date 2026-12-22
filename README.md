# Mihon Gateway

Reads manga sites through [Mihon](https://github.com/mihonapp/mihon) extensions, and answers over gRPC. It runs the extensions on a normal JVM, with the AndroidCompat layer of [Suwayomi-Server](https://github.com/Suwayomi/Suwayomi-Server).

It has no database. A manga is known by its source and its url. The gateway keeps only the installed extensions, their preferences, cookies and local storage.

## Start it

```bash
docker compose up -d
```

or, with JDK 21:

```bash
./gradlew run --args="--port 50051"
```

The port is `--port`, or else `GRPC_PORT`, or else 50051.

## Calls

[`manga_service.proto`](src/main/proto/manga_service.proto) has every message.

| Subject | Calls |
|---|---|
| Extensions | `ListExtensions`, `InstallExtension`, `UpdateExtension`, `UninstallExtension` |
| Sources and their preferences | `ListSources`, `GetSourcePreferences`, `SetSourcePreference` |
| Reading manga | `GetPopularManga`, `GetLatestManga`, `SearchManga`, `ReadManga`, `GetImage` |
| Cookies | `SetCookies`, `GetCookies`, `ClearCookies` |

`ReadManga` always answers the chapters, in the site's order, each url once. With `details` it also answers everything about the manga. Without, `manga` holds only the `url` and `memo` to use from now on. Extensions for API 1.6 answer both parts from one request to the site when they can.

`ListExtensions` still answers when the repository is down, with the last index it read and everything that is installed. `ListSources` leaves out a source that cannot say its own name or address, and logs why.

### Fields that need a word

An empty field means that the extension did not say.

| Field | Meaning |
|---|---|
| `memo` | The extension's own notes, a JSON object. Send it back with the next request for the same manga or chapter. Some extensions cannot work without it. |
| `Manga.status` | `UNKNOWN`, `ONGOING`, `COMPLETED`, `LICENSED`, `PUBLISHING_FINISHED`, `CANCELLED` or `ON_HIATUS` |
| `Manga.tracker_ids` | The manga's id on `anilist`, `myanimelist`, `mangaupdates`, `mangabaka` and others, written the way the extension writes it |
| `Manga.content_rating` | `everyone`, `teen`, `mature` or `adults` |
| `Manga.type` | `manhwa`, `manhua`, `novel`, `comic` or `manga`, when a genre names one |
| `language`, `original_language` | A BCP 47 tag, such as `ko` |
| `Chapter.number`, `volume` | Text, because 6.1 and 6.10 are different chapters. The extension's own number, never one read from the name. |
| `Chapter.locked` | It cannot be read yet, or only by paying. `opens_at` says when it opens, or opened, if the extension knows. |
| `date_upload`, `opens_at` | Milliseconds since 1970. 0 means unknown. |

### Failures

A failed call carries a `google.rpc.ErrorInfo` with the domain `mihon-gateway`.

| Reason | Meaning |
|---|---|
| `SITE_RATE_LIMITED` | The site asked us to slow down. |
| `SITE_BLOCKED` | The site refused us, or its protection stopped us. The gateway does not try to get around that. |
| `SITE_NOT_FOUND` | The manga's own page is gone (404 or 410). |
| `SITE_DOWN` | The site did not answer, or not in time, or answered with a server error. |
| `UNREADABLE` | The extension could not make sense of what the site sent, or could not run here, or stopped with words of its own. Also an image above 32 MB. |
| `REFUSED` | We cannot do this: extension not installed or not safe to install, source unknown, preference or cookie not accepted. The message says why, and nothing was changed. |
| `BUSY` | This manga is already being read, or the source already answers 20 calls. |

Its metadata has `http_status`, when the site sent one, and `retry_after_seconds`, when the site said how long to wait, at most a day. A site behind Cloudflare that is simply down is `SITE_BLOCKED` with the status 503.

Any other status is a fault of the gateway itself.

## Extensions

They come from the [Keiyoushi](https://github.com/keiyoushi/extensions) repository. An extension is code from the internet that runs inside this process, so the gateway checks before it loads one:

- the APK is the version the index names, and is signed with the key the index names
- every file in the JAR is signed with that key, and the JAR loads no code from elsewhere
- the JAR was built from the same release as the APK
- an update is signed with the key of the installed version

The index is read again after five minutes, because GitHub lets us keep it that long. So a new version can take five minutes to show up.

Extension API 1.3 to 1.6 is supported. Extensions look up by reflection which members of API 1.7 the app has, and fill in only those. That is why `SManga` and `SChapter` have the exact names and types of [tachiyomix](https://github.com/mihonapp/tachiyomix), and why `ExtensionApiTest` guards them.

## Where things are

| Folder in `src/main/kotlin` | What it has |
|---|---|
| `moe/radar/mihon_gateway` | `Main` starts everything, `Gateway` puts the parts together, `AndroidEnvironment` starts what extensions expect of Android |
| `moe/radar/mihon_gateway/service` | The calls by subject, the translation to proto (`ToProto`) and of failures (`Errors`) |
| `moe/radar/mihon_gateway/extension` | The index, installing, checking and loading extensions |
| `moe/radar/mihon_gateway/network` | How many requests may run at once, and how long a site asked us to wait |
| `moe/radar/mihon_gateway/telemetry` | Traces and log fields, from the caller to the site. It also carries the requested wait to OkHttp's threads. |
| `moe/radar/mihon_gateway/browser` | A headless browser for extensions that need a WebView. Each WebView has its own, on its own thread, so a page that hangs holds up no other. It closes with the WebView, with the next page, or after five minutes. AndroidCompat's `HeadlessWebViewProvider` finds `PlaywrightWebViewFallback` and its methods by name. AndroidCompat's main thread can miss what is posted while it falls asleep, and then hangs for good, so we post only once it sleeps. |
| `moe/radar/mihon_gateway/config` | The proxy settings of `server.conf` |
| `eu/kanade`, `suwayomi` | Code from Mihon and Suwayomi that extensions build on |

## Configuration

The container keeps everything in `/home/mihon/.local/share/mihon_gateway`, or in `DATA_DIR`. Mount a volume there, as `docker-compose.yml` does. Without one, installed extensions, preferences and cookies are lost with the container.

`server.conf` in that folder can set a proxy. [`server-reference.conf`](src/main/resources/server-reference.conf) has the defaults. `proxyType` is `HTTP` or `SOCKS`. `rateLimitMultiplier` multiplies how often a source may ask its site while the proxy is on.

The standard `OTEL_*` variables set up tracing.

The Playwright version in the `Dockerfile` has to be the one in `build.gradle.kts`.

## Tests

```bash
./gradlew test
```

They need no site and no repository: the extensions they install are real releases, kept in `src/test/resources/extensions`. The first run downloads the browsers of Playwright.

## Licence

[Mozilla Public License 2.0](LICENSE). It builds on Suwayomi-Server, Mihon and Tachiyomi.
