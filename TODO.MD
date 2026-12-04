# TODO: raport de analiză (SOS Mesh Offline)

Raportul a fost făcut pe codul din `index.html`, `service-worker.js`, `app/` și `.github/workflows/build.yml`.

## Rezolvat

- [x] Ștergere grup (proprietar și admin): marcajul „șters" se scrie înainte de curățarea datelor.
- [x] Coadă SOS: upload și ștergere SOS au executor propriu, nu mai stau după sondaje.
- [x] Validare cod grup (litere și cifre, 6-20 caractere) înainte de URL-urile Firebase.
- [x] Bluetooth: erorile de pornire a retransmisiei și a scanării apar în status.
- [x] WebView: depanarea (`chrome://inspect`) doar în build-urile debuggable.
- [x] Link-uri externe: doar `https`, `http`, `sms`, `tel`, `mailto`, `geo`.
- [x] `allowBackup="false"`, ca datele de cont să nu iasă prin backup ADB.
- [x] Autentificare anonimă Firebase (web și Android), cu `auth` pe fiecare cerere.
- [x] Reguli Firebase pe `auth.uid` în `database.rules.json`. Înlocuiesc `firebase-rules.json`, care nu acoperea `/g`, `/meta`, `/owners`.
- [x] Codul admin nu mai e stocat în DB. Adminul e uid-ul din `/config/admins/{uid}`.
- [x] Cheia Web API e în `index.html`, în copia din `app/src/main/assets/` și în `CloudAuth.kt`.

## Deschis: pași manuali

- [ ] Publică `database.rules.json` în Firebase Console (Realtime Database → Rules → Publish). Până atunci cloudul nu scrie.
- [ ] Testează regulile în Rules Playground sau emulator înainte de publicare. Nu s-a făcut.
- [ ] Adaugă uid-ul adminului în `/config/admins/{uid}` = `true`. Uid-ul apare în butonul Admin din pagina web.

## Deschis: riscuri și decizii

- [ ] Limita de 3 grupuri per proprietar e doar în aplicație. Regulile nu o impun (`numChildren` a fost scos la cererea ta).
- [ ] Oricine poate crea un cont anonim. Grupurile private se bazează pe ID-ul secret (hash din nume și parolă), iar `/g/$gid` se poate citi de orice cont anonim care cunoaște ID-ul.
- [ ] Cheia Web API e publică. Protecția vine din regulile Firebase, nu din cheie.
- [ ] Commit-urile `c8de962` și `d63dc3e` au autorul `Claude <noreply@anthropic.com>`. Rescrierea lor cere force-push pe `main`. Nu s-a făcut.
- [ ] Kotlin nu se compilează local (nu există `kotlinc`). Verificarea e doar în CI.

## Deschis: performanță și baterie

- [ ] Sondajul la 20 s descarcă tot `presence` și `sos` al grupului. În GLOBAL crește cu numărul de utilizatori. De evaluat stream (SSE) sau descărcare doar `sos` în modul economic.
- [ ] `uploadPresence` trimite GPS la 60 s chiar și fără mișcare.
- [ ] Ceasul telefonului e folosit pentru vârsta alarmelor. Telefoane cu ora diferită pot da alarme expirate prea devreme sau prea târziu.
- [ ] Android poate opri scanarea în fundal. Serviciul nu are watchdog de repornire.
- [ ] Coadă persistentă pentru upload SOS, cu retry când revine internetul. Acum starea e în memorie, iar `uploadAlert` nu reîncearcă.

## Deschis: CI

- [ ] `softprops/action-gh-release` publică APK pe fiecare push în `main`, fără semnătură de release.
- [ ] Erori de cache în CI (`Our services aren't available`). Nu blochează build-ul, dar umplu logurile.
- [ ] `setup-java` v4 e deprecat. Se poate trece la v5.

## Regulă de versiune

- La fiecare commit se incrementează `APP_VERSION` din `index.html` (V.0.0.1 → V.0.0.2 → V.0.0.3 …). Versiunea apare în Setări → Despre.
- APK-ul are versiunea separată din Gradle; nu e legată automat de `APP_VERSION`.

## Identitate și prezență (V.0.0.1)

- `getDeviceId()` (ANDROID_ID, prefix `apk-`) e expus doar în APK. Se salvează în nodul de prezență ca `device`, doar pentru admin.
- Admin-ul rămâne legat de uid-ul Firebase (`/config/admins/{uid}`), nu de ANDROID_ID: regulile nu pot verifica un ID de dispozitiv, deci ar putea fi falsificat. După reinstalare, uid-ul anonim se schimbă și adminul trebuie adăugat din nou.
- Prezența e în `/presence/{uid}` cu `platform` și `lastSeen`, reînnoită la 60 s. REST nu are `onDisconnect`, deci contorul din Admin numără doar noduri cu `lastSeen` mai nou de 150 s.
