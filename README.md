# Mihon Gateway

Reads manga sites through [Mihon](https://github.com/mihonapp/mihon) extensions, and answers over gRPC. It runs the extensions on a normal JVM, with the AndroidCompat layer of [Suwayomi-Server](https://github.com/Suwayomi/Suwayomi-Server).

It has no database. A manga is known by its source and its url. The gateway keeps installed extensions, their preferences, cookies, local storage and recent screenshots of failed browser checks.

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
| Sources and their preferences | `ListSources`, `GetSourcePreferences`, `SetSourcePreference`, `GetRequestLimit` |
| Reading manga | `GetPopularManga`, `GetLatestManga`, `SearchManga`, `ReadManga` |
| Reading chapters | `ListPages`, `GetImage` |
| Cookies | `SetCookies`, `GetCookies`, `ClearCookies` |
| Imported proxies | `GetWebshareProxies`, `ImportWebshareProxies`, `RemoveWebshareProxy` |

Extensions keep what a site answered for a few minutes, usually ten. `GetLatestManga` asks the site every time, because it is asked for news.

`ReadManga` always answers the chapters, in the site's order, each url once. With `details` it also answers everything about the manga. Without, `manga` holds only the `url` and `memo` to use from now on. Extensions for API 1.6 answer both parts from one request to the site when they can.

`group_votes` holds what readers think of the groups of this manga, likes minus dislikes. Only Atsumaru has them. The gateway reads them from the page its extension loads anyway, so they cost no request, and leaves them empty when that page looks different.

`ListPages` answers the pages of a chapter in reading order. It takes the chapter's `url`, `name` and `memo` as `ReadManga` gave them. A chapter that only members can read can have no pages. The list is for reading now: many sites give their pictures an address that ends after minutes or hours.

`GetImage` loads a cover or a page. For a page, send `image_url` as `url`, and `page_url`, both as `ListPages` gave them.

`ListExtensions` still answers when the repository is down, with the last index it read and everything that is installed. `ListSources` leaves out a source that cannot say its own name or address, and logs why.

`GetRequestLimit` answers how many requests a minute an extension allows itself. Extensions do not say it, so an unused copy of the extension sends invented requests, with no way to the site, and we watch when it starts to wait. The answer can be a little too low, and takes as long as the extension's own pause. 0 means that it never waited, or that it could not be tried.

`GetCookies` lists the host's unexpired cookies across paths. Outgoing requests use only cookies that match the host, path and protocol. A site can expire a single cookie without deleting another of the same name on a different path. Session cookies from HTTP and WebView stay in memory until the gateway stops.

### Fields that need a word

An empty field means that the extension did not say.

| Field | Meaning |
|---|---|
| `memo` | The extension's own notes, a JSON object. Send it back with the next request for the same manga or chapter. Some extensions cannot work without it. What a manga's memo says about its chapters is not handed to the extension, because it would then answer only that nothing is new. |
| `Manga.status` | `UNKNOWN`, `ONGOING`, `COMPLETED`, `LICENSED`, `PUBLISHING_FINISHED`, `CANCELLED` or `ON_HIATUS` |
| `Manga.tracker_ids` | The manga's id on `anilist`, `myanimelist`, `mangaupdates`, `mangabaka` and others, written the way the extension writes it |
| `Manga.content_rating` | `everyone`, `teen`, `mature` or `adults` |
| `Manga.type` | `manhwa`, `manhua`, `novel`, `comic` or `manga`, when a genre names one |
| `language`, `original_language` | A BCP 47 tag, such as `ko` |
| `Chapter.number`, `volume` | Text, because 6.1 and 6.10 are different chapters. The extension's own number, never one read from the name. |
| `Chapter.locked` | It cannot be read yet, or only by paying. `opens_at` says when it opens, or opened, if the extension knows. |
| `date_upload`, `opens_at` | Milliseconds since 1970. 0 means unknown. |
| `Page.needs_gateway` | The picture has to come from `GetImage`. Without it, whoever reads can load `image_url` from the site. |
| `Page.headers` | What has to be sent along then. Empty when `needs_gateway` is set. |
| `Page.image_url` | Empty when the extension has to look it up first. `GetImage` does that. |

### Which pictures need the gateway

Some extensions put a picture together, decrypt it or draw words on it after it was loaded. They do not say so. So `ListPages` lets the extension handle an invented picture, with no way to the site, and looks at what it does. A picture can be loaded without us when all of this is true:

- the extension has no `getImage` of its own
- `image_url` is a whole address without a `#`. What stands behind it is never sent, so it is a note from the extension to itself.
- the extension sends exactly one request, to `image_url`, without cookies of its own and without asking the site for anything else
- it hands on the invented picture unread and unchanged

Pages with the same host, file ending, query names and headers are tried once, because extensions limit their own pace.

The user agent, cookies and whatever every client sets itself are not in `headers`. An extension that decides by a header of the site's answer cannot be found out this way. Whoever cannot show a picture it loaded should ask `GetImage` for it.

### Failures

A failed call carries a `google.rpc.ErrorInfo` with the domain `mihon-gateway`.

| Reason | Meaning |
|---|---|
| `SITE_RATE_LIMITED` | The site asked us to slow down. |
| `SITE_BLOCKED` | The site refused us, or Cloudflare stopped us and its check did not pass in our browser. The gateway solves no captcha. |
| `SITE_NOT_FOUND` | The page of the manga or the chapter is gone or not for us: 404, 410, 451 (not in our country), redirects without an end, or an extension that says "Series not found" or "Novels are not supported". |
| `SITE_DOWN` | The site did not answer, or not in time, or answered with a server error. Or its address leads into our own network. |
| `PROXY_DOWN` | None of our proxies can be reached, or the site's HTTP proxy refused our password. The site was not asked, and is not to blame. |
| `UNREADABLE` | The extension could not make sense of what the site sent, or could not run here, or stopped with words of its own. Also an image above 32 MB. |
| `REFUSED` | We cannot do this: extension not installed or not safe to install, source unknown, preference or cookie not accepted. The message says why, and nothing was changed. |
| `BUSY` | This manga is already being read, or the source already answers 20 calls. |

Its metadata has `http_status`, when the site sent one, and `retry_after_seconds`, when the site said how long to wait, at most a day. When the site refused with a page, `page_title` and `page_text` have its title and the first 1,000 characters of its text, without internet addresses. A site behind Cloudflare that is simply down is `SITE_BLOCKED` with the status 503.

Any other status is a fault of the gateway itself.

After Cloudflare refused us, or its check did not pass, the gateway pauses OkHttp requests to the same scheme, host and port. It uses the site's `Retry-After` (up to one day) or one minute if no positive wait was given. During that pause the caller gets `SITE_BLOCKED` with the original status and the remaining `retry_after_seconds`. These local refusals do not extend the pause. The pause lives in memory and expires without sending a probe.

### Browser checks

Cloudflare can stop a request with a challenge, which it marks with the header `cf-mitigated: challenge`. The gateway then opens that address in Chromium, with the site's proxy, the user agent of the stopped request and the cookies it has. The browser is told to say that user agent in its client hints too, because it would otherwise tell the site that it is headless. When the site sets `cf_clearance`, or its own page takes the place of the challenge, the cookies of the browser are handed to OkHttp and the request is asked again, once. One browser runs per site at a time, and whoever else is stopped by that site waits for its result. The browser waits up to 30 seconds. A check that wants a person to click on something is not passed.

Any other 403 or 503 is the site's own answer and goes to the extension, also when Cloudflare hands it on. MangaFire, for one, answers 403 when it wants its captcha solved, and its extension handles that itself. A 403 counts as Cloudflare's only when the answer is one of Cloudflare's own pages. A 503 from Cloudflare is counted as its refusal, because a site behind Cloudflare that is simply down answers that way.

Set `server.network.passBrowserChecks = false` to refuse a challenge at once.

The log says when a browser check starts. If it fails, look for the warning with the same `traceId`. It gives the reason, elapsed time in `durationMs` and, when Chromium could take a screenshot, the PNG path in `screenshot`. Only the path goes to the log collector. The image may show private page content.

With Docker Compose, open the file in `./data/browser-checks/` on the host. For a named volume, copy the file from the container using the path in the warning.

```bash
docker cp mihon-gateway:/home/mihon/.local/share/mihon_gateway/browser-checks/check-123.png .
```

The gateway keeps the latest 20 screenshots across all sites. Set `server.network.browserScreenshots = 0` in `server.conf` to stop new captures. Existing files remain until removed.

If Cloudflare refuses a request without a challenge, no browser opens. The error gives the host, HTTP status and Cloudflare Ray ID when available. It also distinguishes a blocked retry after a successful check from a local pause. Neither produces a screenshot.

## Extensions

They come from the [Keiyoushi](https://github.com/keiyoushi/extensions) repository. An extension is code from the internet that runs inside this process, so the gateway checks before it loads one:

- the APK is the version the index names, and is signed with the key the index names
- every file in the JAR is signed with that key, and the JAR loads no code from elsewhere
- the JAR was built from the same release as the APK
- an update is signed with the key of the installed version

### Versions of the extension API

The index is read again after five minutes, because GitHub lets us keep it that long. So a new version can take five minutes to show up.

Extension API 1.3 to 1.6 is supported. Extensions look up by reflection which members of API 1.7 the app has, and fill in only those. That is why `SManga` and `SChapter` have the exact names and types of [tachiyomix](https://github.com/mihonapp/tachiyomix), and why `ExtensionApiTest` guards them.

## What it tells about itself

It sends traces, metrics and the log to `OTEL_EXPORTER_OTLP_ENDPOINT`. Of the questions that went well it sends the line of every tenth, marked `sent: 1 of 10`, because there can be thousands an hour. The other standard `OTEL_*` variables work too. Without that address it sends nothing.

In the folder `telemetry`, `Instruments` has all names. `CallTracing` measures a call to us, `SourceCallMetrics` a question to a source, and `SiteRequestMeasuring` a request to a site.

| Metric | Labels | Answers |
|---|---|---|
| `rpc.server.call.duration` | `rpc.method`, `rpc.response.status_code`, `error.type` | How are the calls to us doing? |
| `source.question.duration` | `source`, `question`, `outcome` | Which site is slow or failing, and how? |
| `http.client.request.duration` | `server.address`, `http.response.status_code`, `error.type`, `proxy` | Is it the site, the way there, or the extension? |
| `http.client.active_requests` | `server.address` | Is something piling up? |
| `proxy.connect.failures` | `proxy` | Which proxy is bad? |
| `proxy.resting` | `proxy` | Which proxies are out right now? 1 rests, 0 is in use. |
| `extension.installed` | `extension`, `version` | What was running when it broke? |
| `jvm.memory.*`, `jvm.gc.duration`, `jvm.thread.count` | `jvm.memory.type` and others | Is it running out of memory? |

All durations are in seconds. Calls and requests also carry the labels that the conventions of OpenTelemetry ask for: `rpc.system.name`, `http.request.method` and `server.port`.

- `source` is the key that moe_radar uses, such as `mangafire_en`.
- `question` is `popular`, `latest`, `search`, `read`, `pages` or `image`.
- `outcome` is `ok`, a reason from the table of failures, `CANCELLED` when the caller stopped waiting, or `UNKNOWN` for a fault of the gateway.
- A read that is refused because the same manga is already being read never becomes a question. Only `rpc.server.call.duration` shows it, as `ABORTED`.
- `proxy` is `none` without one.
- `error.type` of a request is its status from 400 on, the Java exception, or `canceled` when we stopped waiting.

A request to a site lasts from choosing its proxy and looking up its address until its answer was read. Waiting for the extension's own rate limit comes before that and does not count. Requests of the headless browser are not measured.

### The log

Every question writes one line. A failed one is a warning with the reason and the stack trace. `siteMs` is the time in which at least one request was under way. The rest of `durationMs` went by without one: the extension's own rate limit, its work on the answers, the headless browser, or a queue, because OkHttp sends a host five requests at a time.

```json
{"message":"read mangafire_en ok: 57 chapters, 20.3s","source":"mangafire_en","question":"read","outcome":"ok","durationMs":20310,"requests":3,"siteMs":1240,"proxy":"none","chapters":57,"traceId":"4bf92f3577b34da6a3ce929d0e0e4736"}
```

With `LOG_LEVEL=DEBUG` every single request to a site has a line too. No address in a log line or a trace has a query, because tokens live there.

### Health

The standard gRPC health service says `SERVING` once the installed extensions are loaded, and `NOT_SERVING` while the gateway shuts down. It then waits up to 5 seconds for calls that still run, and sends its last traces and metrics before Docker kills it after 10.

Docker asks it with `healthcheck.sh`, every 30 seconds. After ten checks in a row without a good answer, the script ends the Java process, so that Docker starts the container again. That needs a restart policy, as in `docker-compose.yml`. It also needs `tini` as the first process of the container, because Linux does not let the first one be ended from inside.

## Where things are

| Folder in `src/main/kotlin` | What it has |
|---|---|
| `moe/radar/mihon_gateway` | `Main` starts everything, `Gateway` puts the parts together, `AndroidEnvironment` starts what extensions expect of Android |
| `moe/radar/mihon_gateway/service` | The calls by subject, the translation to proto (`ToProto`) and of failures (`Errors`) |
| `moe/radar/mihon_gateway/image` | Which pictures can be loaded without us |
| `moe/radar/mihon_gateway/extension` | The index, installing, checking and loading extensions |
| `moe/radar/mihon_gateway/network` | How many requests may run at once, how long a site asked us to wait, when an answer has to be fresh, which proxy a site goes through, and that no request goes into our own network |
| `moe/radar/mihon_gateway/telemetry` | Traces, metrics and log lines, from the caller to the site. The trace also carries the requested wait, and that an answer has to be fresh, to OkHttp's threads. |
| `moe/radar/mihon_gateway/browser` | A headless browser for extensions that need a WebView. Each WebView has its own, on its own thread, so a page that hangs holds up no other. It closes with the WebView, with the next page, or after five minutes. AndroidCompat uses the `BrowserPage` interface. Playwright keeps processing events after a page loads so delayed JavaScript calls can reach the extension. AndroidCompat's main thread can miss what is posted while it falls asleep, and then hangs for good, so we post only once it sleeps. `BrowserCheck` passes a check of Cloudflare in that browser, one per site at a time. |
| `moe/radar/mihon_gateway/config` | The network settings of `server.conf` |
| `eu/kanade`, `suwayomi` | Code from Mihon and Suwayomi that extensions build on |

### AndroidCompat

It is the one of Suwayomi-Server at commit `c10e0a66`. What it does not implement itself comes from stubs: a jar on Suwayomi's branch `android-jar`, pinned to commit `adb5578f` in `build.gradle.kts` and `AndroidCompat/build.gradle.kts`. The jar leaves out every class that AndroidCompat has, so the two are only right together.

These files are ours, or changed by us:

| File | Why |
|---|---|
| `HeadlessWebViewProvider`, `BrowserPage`, `LocalStorageManager`, `AndroidCompatInitializer` | WebViews open HTTP, HTTPS and data URLs in Playwright. HTML supplied by an extension runs with its base address without fetching that address. Empty documents still use the local storage implementation. Suwayomi uses JCEF. Its browser classes and `org/chromium` are left out here. |
| `KcefWebSettings` | Suwayomi's now claims to be an Android phone. |
| `ShadowPausedMessageQueue` | In Suwayomi's, work that is posted while a thread falls asleep can be lost. `PostedWorkTest` guards it. |
| `ApplicationRootDir` | `DATA_DIR` |
| `Preference` | A preference without a default value |

An extension may log a missing `org.chromium.support_lib_glue.SupportLibReflectionUtil`. [AndroidX WebKit](https://github.com/androidx/androidx/blob/androidx-main/webkit/webkit/src/main/java/androidx/webkit/internal/WebViewGlueCommunicator.java) handles that case by reporting no extra features from the Android WebView package. The extension can still use the standard WebView calls above.

## Configuration

The container keeps everything in `/home/mihon/.local/share/mihon_gateway`, or in `DATA_DIR`. Mount a volume there, as `docker-compose.yml` does. Without one, installed extensions, preferences and cookies are lost with the container.

A browser, for a check of Cloudflare or for a WebView of an extension, needs a few hundred MB beside the JVM. Let the container use more than the JVM alone, or the kernel ends it when the first one opens.

`server.conf` in that folder changes the settings. [`server-reference.conf`](src/main/resources/server-reference.conf) has the defaults.

Extensions bring their own code, but use our libraries. So Kotlin, coroutines, serialization, OkHttp and jsoup in `build.gradle.kts` have to be at least as new as in [their build](https://github.com/keiyoushi/extensions-source/blob/main/gradle/libs.versions.toml). If one is too old, an extension fails with `NoSuchMethodError`.

The Docker build installs Chromium with the Playwright CLI from the gateway’s own Java libraries. Update Playwright in `build.gradle.kts`.

### Our own network

A site can list a picture at `http://192.168.1.1/`, or send us there. So the client that all extensions share asks only addresses outside: not this machine, no private or link-local network, not Tailscale (100.64.0.0/10), and the same for IPv6. It looks at the address it is about to connect to, so names that lead inside and redirects are covered too.

The proxies in the settings may be inside. A proxy looks up names itself, so the gateway looks them up as well before it asks. A name that only the proxy knows goes through.

The gateway checks the initial browser address and requests for resources from supplied documents. Chromium makes its own connections, including redirects. Keep the network firewall on the container to block access to the home network.

### Proxies

In Moe Radar, open **Sources → Atsumaru → Settings** and turn on **Proxy rotation**. Every source has this switch, including sources without extension settings. The choice is saved by source ID and applies to new requests immediately. Other sources stay direct, even when they use the same domain. Direct requests and proxied requests have separate Cloudflare pauses.

In Moe Radar, open **Settings → Webshare** and import the HTTP proxy list from Webshare's Direct export. Each line contains `IPv4:port:username:password` or `IPv4:port` for IP authentication. Imports merge by address and port. Reimport an address to update its password. The dashboard can remove individual imports and only receives addresses and ports back. The limit is 500 imported proxies and 64 KiB per import. Changes apply to new calls and reset site assignments.

The gateway stores the list in plain text in `$DATA_DIR/webshare.txt` with owner-only permissions. Keep the data volume and backups private. Use a protected connection to the dashboard. Anyone with access to the private API or gateway can change routing.

You can also configure proxies through `PROXIES` or `server.conf` and restart the gateway. These entries stay separate from the imported list and take part in the same pool. Imports cannot replace or remove them, and when a proxy is in both, the one in the settings counts. With no proxies, leave the switch off. A source with the switch on returns `PROXY_DOWN` if the pool is empty or unreachable.

**Upgrade** — Previously, setting `PROXIES` or `proxies` sent all requests through the pool. To keep that behavior, set `server.network.proxyByDefault = true` before upgrading. Set `rotateEveryMinutes = 0` to retain the previous fixed assignments.

```hocon
server.network {
  proxies = ["http://user:password@proxy.example:8080", "socks5://10.0.0.7:1080"]
  proxyByDefault = false
  rotateEveryMinutes = 720
}
```

| Setting | Meaning |
|---|---|
| `proxies` | The proxies that sites are spread over. In a password, special characters are written like `%40` for `@`. A wrong address stops the start. |
| `PROXIES` | An environment variable with the same addresses, separated by commas. It counts instead of `proxies`, unless it is empty. |
| `proxyByDefault` | Whether to use the pool for sources without a saved choice and for requests outside a source call, including extension downloads. Defaults to false. |
| `rotateEveryMinutes` | With multiple proxies a site moves on to the next one after this many minutes. Defaults to 720 (12 hours). Use 0 for a fixed proxy. A connection that is still open then carries one last request. |
| `passBrowserChecks` | Whether a check of Cloudflare is passed in the gateway's browser. `false` refuses a challenge at once. |
| `browserScreenshots` | Number of failed checks to keep as PNGs in `$DATA_DIR/browser-checks`. Defaults to 20. Use 0 to disable capture. |

- A site keeps its proxy, so that its cookies and sessions stay together. The hosts of one domain are one site. A new site gets the proxy with the fewest sites. After a restart all sites are new.
- A proxy that cannot be reached rests for 1 minute, then 5, then 15. Until it is back, its sites use the next one in the list.
- What a site answers never changes its proxy, and neither does a site that hangs up.
- When all proxies rest, calls fail with `PROXY_DOWN` instead of going out directly.
- A SOCKS5 proxy that refuses our password looks like `SITE_DOWN`, because Java does not tell the two apart.
- The headless browser uses the site's proxy too, for everything a page loads. WebRTC cannot go around it. The browser cannot use a SOCKS5 proxy with a password: the page fails, and the extension and the log hear why.
- A source keeps its own pace, no matter how many proxies there are.
- A client that an extension builds from nothing goes out directly. The gateway cannot see it.

Logs and errors call a proxy `host:port`. Only the proxy itself gets its password, and never a site that asks for one.

The gateway does not start while `server.conf` or the environment still has a setting from before there were several proxies: `proxyEnabled`, `proxyType`, `proxyHost`, `proxyPort`, `proxyUsername`, `proxyPassword` or `rateLimitMultiplier`. It says what replaces it.

## Tests

```bash
./gradlew test
```

They need no site and no repository: the extensions they install are real releases, kept in `src/test/resources/extensions`. The first run downloads the browsers of Playwright.

## Licence

[Mozilla Public License 2.0](LICENSE). It builds on Suwayomi-Server, Mihon and Tachiyomi.
