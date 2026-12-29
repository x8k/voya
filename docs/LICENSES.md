# Licenze e compatibilità

Data dell'audit: 2026-12-29  
Base verificata: `df9bc27144a23a1ea3a108b3690924267008948d`  
Licenza di Voya: **GPL-3.0-only**

## Ambito della licenza

La GPL-3.0-only si applica al codice e alla documentazione originali di Voya.
Non rilicenzia i componenti di terzi, che conservano le proprie licenze,
copyright e notice. Il testo GPL è in [LICENSE](../LICENSE), le notice in
[NOTICE](../NOTICE).

La GPLv3 è preferita alla GPLv2 perché la FSF indica Apache License 2.0 come
compatibile con GPLv3 e non con GPLv2. La scelta non elimina gli obblighi
delle singole licenze, per esempio conservare copyright, notice e copie dei
testi quando necessari.

## Dipendenze dirette e software incluso

| Componente | Versione | Uso | Licenza verificata | Compatibilità e confine |
| --- | --- | --- | --- | --- |
| Gradle Wrapper e script | distribuzione 9.9.4 | File inclusi nel repository | Apache-2.0 | Compatibile con GPLv3. Testi e notice inclusi in `licenses/`. |
| Android Gradle Plugin | 9.5.3 | Solo build | Apache-2.0 | Compatibile con GPLv3. Non è una dipendenza runtime dell'app. |
| JUnit | 4.13.2 | Solo `testImplementation` | EPL-1.0 | **Non compatibile con la GPL secondo la FSF.** Non è incluso nell'APK e non viene rilicenziato. |
| JSON-java | 20261213 | Solo `testImplementation` | Public Domain | La FSF indica il pubblico dominio come compatibile con la GPL. Non è incluso nell'APK. |
| Robolectric | 4.18.1 | Solo `testImplementation` | MIT con sottoinsiemi Apache-2.0 | Compatibile con GPLv3. Non è incluso nell'APK. |
| Android SDK Platform 37, Build Tools 36 e JDK 17 | Requisiti esterni | Build e installazione | Licenze delle rispettive distribuzioni | Non sono rilicenziati né inclusi come sorgenti Voya. Nessuna compatibilità GPL viene presunta per una loro redistribuzione. |

In `app/build.gradle.kts` non risulta una dipendenza `implementation` o
`api`: le tre dipendenze dichiarate sono `testImplementation`. Il codice
principale importa `org.json` dalle API della piattaforma Android; l'artefatto
`org.json:json:20261213` serve ai test JVM e non va confuso con quell'API di
sistema.

## Limite di compatibilità

Non è corretto affermare che tutto l'ambiente di build sia GPL-compatibile.
JUnit 4.13.2 usa EPL-1.0, che la FSF classifica come incompatibile con la GPL.
La dipendenza diretta è dichiarata solo per i test e il suo artifact non è
destinato all'APK. Questo non rende compatibili eventuali opere combinate:
una distribuzione che combini o includa JUnit con codice coperto dalla GPL
richiede una verifica separata.

Android SDK e JDK sono prerequisiti esterni con termini propri. La sezione 4.1
dell'Android SDK License Agreement afferma che Google non acquisisce diritti
sulle applicazioni sviluppate con l'SDK; questo non trasforma l'SDK in software
GPL né autorizza a rilicenziarlo.

## Verifica e limiti dell'audit

Sono state controllate le dipendenze dirette dichiarate, gli import dei sorgenti
letti e i file di terzi presenti nel repository. Non è stata generata una
scansione completa di tutti i transitivi né ispezionato l'APK finale. Prima di
una distribuzione pubblica binaria vanno verificati il report delle dipendenze
effettivamente pacchettate e le relative notice.

Questo documento è una registrazione tecnica delle fonti, non un parere legale.

## Fonti primarie e autorevoli

- [GNU GPLv3](https://www.gnu.org/licenses/gpl-3.0.html) e [FSF license list](https://www.gnu.org/licenses/license-list.html), sezioni Apache2, EPL e Public Domain.
- [Gradle 9.9.4 LICENSE](https://github.com/gradle/gradle/blob/v9.9.4/LICENSE) e [NOTICE](https://github.com/gradle/gradle/blob/v9.9.4/packaging/distributions-full/src/toplevel/NOTICE).
- [JUnit 4.13.2 LICENSE](https://github.com/junit-team/junit4/blob/r4.13.2/LICENSE-junit.txt).
- [JSON-java 20261213 LICENSE](https://github.com/stleary/JSON-java/blob/20261213/LICENSE) e [README](https://github.com/stleary/JSON-java/blob/20261213/README.md).
- [Robolectric 4.18.1 LICENSE](https://github.com/robolectric/robolectric/blob/robolectric-4.18.1/LICENSE) e [POM Maven](https://repo1.maven.org/maven2/org/robolectric/robolectric/4.18.1/robolectric-4.18.1.pom).
- [Sorgente Android Gradle Plugin con header Apache-2.0](https://android.googlesource.com/platform/tools/base/+/master/build-system/gradle/src/main/groovy/com/android/build/gradle/BasePlugin.java).
- [Android SDK License Agreement](https://developer.android.com/studio/terms.html).
- Testi SPDX di riferimento in [license-list-data](https://github.com/spdx/license-list-data).
