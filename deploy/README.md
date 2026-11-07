# Deploy ToonMint

## 0. Fluxul zilnic — fără aprobări

Nu e nevoie de pull request și de niciun click: se face **push direct pe `main`**
(branch protection cere doar check-ul de identitate, nu review). Restul se întâmplă
singur:

1. push pe `main` → CI `native` construiește binarul și rulează smoke test-ul
   (login demo → job **PNG** → job **JPEG** → `COMPLETED`)
2. **doar** dacă smoke-ul trece, CI publică release-ul `native-<sha>`
3. `toonmint-deploy.timer` (la 10 minute) rulează `runtime/deploy.sh`: `git pull`,
   rebuild frontend dacă s-a schimbat `frontend/`, instalează binarul nou, health
   check, rollback automat la eșec

Un commit stricat rămâne pe `main`, dar **nu ajunge pe server**: fără release
publicat, timer-ul nu are ce instala. Pentru cine lucrează cu PR-uri,
`.github/workflows/auto-merge.yml` le mergează singur când build-ul e verde și
repornește build-ul pe `main` (un push făcut cu `GITHUB_TOKEN` nu declanșează
workflow-uri).

Server: `192.168.1.99` (`App-Hosting`), acces prin cheie SSH, user `root`.
Aplicația rulează **doar pe loopback**; traficul public intră prin **Cloudflare Tunnel**
(`cloudflared` → `127.0.0.1:8088` → nginx → SPA + proxy `/api/` → Spring Boot `:8080`).
`runtime/run.sh` activează profilul `prod` implicit pentru ambele variante (native/JVM).
Doar un `SPRING_PROFILES_ACTIVE` setat explicit în environment îl poate suprascrie.
Profilul `prod` nu citește `.env` din checkout.

| Componentă | Locație pe server |
|---|---|
| Binar nativ (preferat) | `/root/ToonMint/runtime/bin/toonmint-backend` |
| Jar backend (fallback JVM) | `/root/ToonMint/runtime/app.jar` |
| Frontend (build Vite) | `/root/ToonMint/runtime/web/` |
| Variabile de mediu | `/etc/toonmint/toonmint.env` |
| Serviciu | `toonmint-api.service`, `ExecStart=/root/ToonMint/runtime/run.sh` (`systemctl restart toonmint-api`) |
| nginx | `/etc/nginx/sites-available/toonmint.conf` (symlink în `sites-enabled`) |
| Snippet headere | `/etc/nginx/snippets/toonmint-security-headers.conf` |

---

## 1. Backend

CI publică un release la fiecare push pe `main`: tag `native-<sha>`, asset
`toonmint-backend-linux-amd64`. `run.sh` preferă automat binarul nativ dacă există
în `bin/`, altfel cade pe `app.jar`, deci trecerea JVM → nativ nu schimbă unit-ul
systemd.

### 1.1 Nativ (recomandat)

Un singur punct de intrare: `runtime/deploy.sh`. Face `git pull` în `/root/ToonMint`
(ca să aducă scripturile la zi), reconstruiește **frontend-ul** dacă s-a schimbat
ceva în `frontend/` și apoi instalează ultimul binar nativ.

```bash
/root/ToonMint/runtime/deploy.sh                       # pull + frontend + ultimul release
/root/ToonMint/runtime/deploy.sh --tag native-<sha>    # un release anume
/root/ToonMint/runtime/deploy.sh --rollback            # revine la binarul anterior
/root/ToonMint/runtime/deploy.sh --skip-frontend      # doar backend-ul
```

Frontend-ul are nevoie de **Node 20.19+ / 22.12+** și `npm` pe server (build-ul Vite
se face local, nu în CI). Serviciul se restartează doar când se schimbă `backend/`
sau `runtime/` — un deploy care aduce doar UI nu întrerupe aplicația.

Dacă vrei doar binarul, fără pull: `/root/ToonMint/runtime/deploy-native.sh --latest`.

**Automat**: `toonmint-deploy.timer` rulează `deploy.sh` la fiecare 10 minute, deci
serverul își ia singur și codul, și binarul.

```bash
scp deploy/systemd/toonmint-deploy.service deploy/systemd/toonmint-deploy.timer \
  192.168.1.99:/etc/systemd/system/
ssh 192.168.1.99 'systemctl daemon-reload && systemctl enable --now toonmint-deploy.timer'
journalctl -u toonmint-deploy -n 20 --no-pager   # ce a făcut fiecare rulare
```

Ce garanționează lanțul: compară metadatele release-ului (tag, mărime, `sha256`)
înainte de a descărca ceva — dacă binarul instalat e deja cel mai nou, iese imediat,
fără 235 MB de trafic la fiecare tick de timer. La instalare verifică `sha256`-ul
publicat de GitHub, validează că fișierul e ELF și are mărime plauzibilă, păstrează
binarul curent ca `bin/toonmint-backend.prev`, repornește `toonmint-api` și face
health check pe `127.0.0.1:8080/actuator/health`; dacă health check-ul pică, revine
singur la versiunea anterioară. Release-ul se marchează ca văzut în `bin/.release`
înainte de restart, ca un release stricat să nu fie reîncercat la nesfârșit.
> ⚠️ **AWT are nevoie de bibliotecile JDK la runtime.** Binarul nativ încarcă
> `libawt`/`libfontmanager` prin `JNI_OnLoad`; fără ele, `run.sh` pornește aplicația,
> `health=UP`, dar **fiecare job moare** cu `UnsatisfiedLinkError: Can't load library:
> awt` și rămâne în `PROCESSING`. `run.sh` adaugă automat `<jdk>/lib` și
> `<jdk>/lib/server` în `LD_LIBRARY_PATH` (suprascrie cu `TOONMINT_JAVA_LIB`); verifică
> în log `[run] java libs=...`. Health check-ul **nu** prinde problema — singurul test
> real e un job dus până la `COMPLETED`.
> Auto-deploy înseamnă și migrații Flyway automate la fiecare release. Dacă vrei
> control, dezactivează timer-ul și rulează `deploy.sh` manual.

### 1.2 JVM (fallback)

```bash
cd backend
mvn -DskipTests package                       # → target/toonmint-backend-<versiune>.jar

ssh 192.168.1.99 'cp -a /root/ToonMint/runtime/app.jar \
  /root/ToonMint/runtime/app.jar.bak.$(date +%Y%m%d-%H%M%S)'

scp target/toonmint-backend-<versiune>.jar 192.168.1.99:/root/ToonMint/runtime/app.jar.new

ssh 192.168.1.99 'set -e
  chown toonmint:toonmint /root/ToonMint/runtime/app.jar.new
  chmod 640               /root/ToonMint/runtime/app.jar.new
  cd /root/ToonMint/runtime && mv app.jar.new app.jar
  systemctl restart toonmint-api
  curl --retry 20 --retry-delay 1 --retry-connrefused \
    -s -o /dev/null -w "api=%{http_code}\n" http://127.0.0.1:8080/api/styles
  journalctl -u toonmint-api -n 20 --no-pager | tail -20'
```

**Rollback:** `mv app.jar.bak.<timestamp> app.jar && systemctl restart toonmint-api`.

> ⚠️ Numele jar-ului conține versiunea din `pom.xml`. După un bump, actualizează comanda.
>
> ⚠️ Cât timp există `bin/toonmint-backend`, `run.sh` ignoră `app.jar`. Ca să revii
> pe JVM, șterge binarul: `rm /root/ToonMint/runtime/bin/toonmint-backend`.

### 1.3 Verificare

Script read-only care confirmă că lanțul e legat cap-coadă (cod, timer, binar,
proces, health):

```bash
/root/ToonMint/deploy/verify-autodeploy.sh; echo "exit=$?"
```

Iese 0 doar dacă nu există niciun FAIL. `WARN` semnalează stări neideale, dar
funcționale (ex. checkout-ul e un commit în urmă, următorul tick îl aduce).

### 1.4 Generarea de imagini pe server

Fără `AI_PROVIDER=gemini` (sau `auto` cu `GEMINI_API_KEY` completat) aplicația cade pe
providerul offline `stub`: imaginile ies dintr-un filtru local de posterizare, identic
pentru toate stilurile. Este modul corect pentru un server fără cheie, dar arată ca o
eroare de generare. Verificare:

```bash
grep -E '^(AI_PROVIDER|GEMINI_IMAGE_MODEL)=' /etc/toonmint/toonmint.env
journalctl -u toonmint-api -n 50 --no-pager | grep -i 'image provider'
```

Previzualizările de stil se scriu în folderul servit de nginx, nu în checkout-ul git:

```bash
STYLE_PREVIEW_BASE_URL=/demo/styles
STYLE_PREVIEW_OUTPUT_DIR=/root/ToonMint/runtime/web/demo/styles
STYLE_PREVIEW_SOURCE=/root/ToonMint/runtime/web/demo/before.jpg
STYLE_PREVIEW_AUTO=true
```

`STYLE_PREVIEW_AUTO=true` generează la pornire imaginile lipsă pentru stilurile noi
adăugate de `styles-sync`; `runtime/deploy.sh` nu le mai șterge la redeploy (exclude
`demo/styles/*` și `demo/after.jpg` din `rsync --delete`).

## 2. Frontend

```bash
cd frontend && npm run build
rsync -az --delete --exclude='demo/styles/*' --exclude='demo/after.jpg' \
  dist/ 192.168.1.99:/root/ToonMint/runtime/web/
```

`index.html` nu se cachează (`no-cache, must-revalidate`), iar `/assets/*` are hash →
`immutable, 1 an`. Deci un deploy nou se vede imediat, fără hard-reload. Excluderile
păstrează previzualizările generate pe server (vezi §1.4) — fără ele, fiecare deploy de
frontend șterge exact stilurile noi.

## 3. nginx — header-e de securitate

Fișierele sursă sunt în acest director:

- `toonmint-security-headers.conf` → se copiază în `/etc/nginx/snippets/`
- `patch-security-headers.py` → inserează `include` în cele 3 locații SPA
  (`/assets/`, `/`, `= /index.html`). Idempotent.

```bash
scp deploy/nginx/toonmint-security-headers.conf 192.168.1.99:/etc/nginx/snippets/
scp deploy/nginx/patch-security-headers.py     192.168.1.99:/tmp/
ssh 192.168.1.99 'set -e
  cp -a /etc/nginx/sites-available/toonmint.conf \
        /etc/nginx/sites-available/toonmint.conf.bak.$(date +%Y%m%d-%H%M%S)
  python3 /tmp/patch-security-headers.py
  nginx -t && systemctl reload nginx'
```

De ce `include` și nu `add_header` în `server`: nginx moștenește `add_header` din
nivelul superior **doar** dacă locația nu are propriile directive. `/assets/` și
`= /index.html` au `add_header Cache-Control`, deci ar pierde headerele globale.

HSTS-ul e dat tot din nginx (`max-age=15552000`, fără `includeSubDomains`), nu din
Cloudflare — Cloudflare lasă headerul de la origine să treacă.

## 4. Verificare rapidă după deploy

```bash
# header-e
curl -sI https://toonmint.cs-hub.xyz/ | grep -iE "strict-transport|x-frame|x-content-type|referrer|permissions"

# rate limiting pe login (al 11-lea = 429)
for i in $(seq 1 11); do
  curl -s -o /dev/null -w "%{http_code} " -X POST https://toonmint.cs-hub.xyz/api/auth/login \
    -H "Content-Type: application/json" -d '{"email":"nobody@example.com","password":"x"}'
done; echo

# webhook (401 = aplicația răspunde, tokenul e configurat)
curl -s -o /dev/null -w "%{http_code}\n" -X POST https://toonmint.cs-hub.xyz/api/webhooks/revenuecat \
  -H "Content-Type: application/json" -d '{"event":{"id":"probe","type":"TEST"}}'
```

> `curl` către rădăcină sau `/api/*` poate primi `403` de la Cloudflare (bot protection).
> Excepția există doar pentru `/api/webhooks/revenuecat`. Pentru restul, testează din browser.
