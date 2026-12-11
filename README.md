# RupeeX

**RupeeX** es un anfitrión nativo para Android que ejecuta en tu teléfono los juegos **que tú mismo has descargado de tu propia consola** (tus archivos `.xci` / `.nsp`, con tus propias `prod.keys`). Sin descargas de juegos, sin cuentas, sin publicidad: eliges tu carpeta, RupeeX crea el pack **en el teléfono** y pulsas *Jugar*.

La interfaz sigue el espíritu de los menús de consola clásica: canales blancos sobre fondo gris claro, botones azules redondeados, reloj en la cabecera y campanita original al terminar cada pack. Todo dibujado por RupeeX, sin usar imágenes ni sonidos de Nintendo.

## Qué hace RupeeX

- **Detecta tu teléfono** (modelo, procesador, GPU, RAM y versión real de Vulkan) y lo muestra siempre en la pantalla principal. Puedes compartirlo por WhatsApp junto al estado de tus claves/firmware.
- **Predice el rendimiento** de cada juego en tu equipo — `[OK]` correrá bien, `[!]` regular, `[X]` difícil o no correrá — y clasifica tu biblioteca en pestañas por esa predicción.
- **Importador propio** (`RupeeXAes` + `RupeeXImporter`, código de RupeeX): abre NSP/XCI/NCA con tus `prod.keys`, parches BKTR contra la base y descompresión LZ4.
- **Archivos separados, un solo pack**: base + actualizaciones + DLC sueltos en la misma carpeta se agrupan por juego. Al crear el pack se usa la base y la actualización más nueva, y cada DLC queda en `aoc/<índice>` del pack. Las actualizaciones intermedias no se extraen: ocupan solo espacio en tu carpeta.
- **Pulsación larga → contenido**: deja el dedo en un juego y verás, separados, su base, sus actualizaciones (con su versión) y sus DLC (#1, #2…), qué está incluido en el pack y qué sigue solo en tu carpeta.
- **Pack completo en el teléfono**: reescritura de módulos, partición y traducción de shaders a SPIR-V y empaquetado final ocurren en el propio móvil; al terminar suena la campanita de RupeeX. El pack queda en `Android/data/com.rupeex/files/packs/<ID>` y puedes borrar los XCI/NSP originales desde la app para recuperar el espacio.
- **Gráficos en Bajo por defecto** (720p, sin AA, FPS estables) para sacar el máximo partido a equipos modestos; sube el nivel a Medio o Alto desde Ajustes cuando tu teléfono pueda.
- **Portadas**: cada tarjeta descarga la imagen pública de la ficha del juego en la tienda de Nintendo y la guarda en caché en tu teléfono (`files/covers/`). Sin red, queda el marco vacío tipo canal.
- **Driver GPU a elegir**: *Sistema* (el del fabricante) o un *driver importado* en ZIP (Turnip para Adreno, PanVK para Mali) que tú instalas desde Ajustes; RupeeX nunca trae binarios de drivers en el repo.
- **Kits firmados propios**: los datos de perfil por juego (`profile.bin`, tablas de shaders) se publican firmados en el repositorio [`rupeex/rupeex-kits`](https://github.com/rupeex/rupeex-kits). La app verifica la firma ECDSA y el SHA-256 antes de usar cada kit. Los kits **no** contienen packs, librerías de shaders compiladas ni nada derivado de tus archivos de juego: solo datos de perfil y de reproducción.
- **Controles en pantalla** configurables (tamaño, transparencia, vibración) y gamepad Bluetooth/USB.
- **Donaciones** (opcionales): Binance Pay al ID `205791545` (ShadowNs, con QR en la app) o PayPal enviando dinero al correo `oswaldotorrees@gmail.com` (sin paypal.me, no disponible en Venezuela). RupeeX es 100 % gratuito para todo el mundo.

## Requisitos honestos

El anfitrión necesita un teléfono con **Vulkan 1.3** real (loader y driver). RupeeX detecta tu versión exacta y te lo dice en la tarjeta de cada juego: si tu equipo reporta Vulkan 1.1, el juego puede correr por dentro pero no se dibujará nada en pantalla. Un driver importado (Turnip/PanVK) puede darte Vulkan 1.3 en equipos cuyo driver de fábrica no lo trae.

RupeeX **no** incluye juegos, claves, firmware ni código de Nintendo. Tú aportas tus archivos y tus `prod.keys` desde tu propia consola.

## Primeros pasos

1. Instala el APK de la pestaña **Releases** (arm64).
2. En **Ajustes**, elige tu archivo `prod.keys` (el archivo, no el `.zip`): RupeeX guarda una copia interna y nunca la sube a ningún servidor.
3. Pulsa **Elegir carpeta de juegos** y apunta a la carpeta de tus `.xci`/`.nsp` (o usa *Crear pack desde un archivo* para uno suelto).
4. Toca un archivo → *Crear pack* → espera la campanita → *Jugar*.
5. Opcional: en **Ajustes** elige nivel gráfico, driver GPU importado, controles, carpeta de firmware/add-ons y la pestaña que se abre al iniciar.

## Compilar

```text
cd rupeex-native/android
gradlew assembleDebug -PnxPackStage="C:\ruta\a\stage"
```

La etapa del generador en el teléfono (`stage/`: CPython, traductores y herramientas) se construye una sola vez en GitHub Actions (workflow `rupeex-packstage`) y se descarga como artefacto; **no** se guarda en el repositorio. La firma de Release se pasa por propiedades de Gradle (`-PreleaseStoreFile`, `-PreleaseStorePassword`, `-PreleaseKeyAlias`, `-PreleaseKeyPassword`); ningún secreto vive en el repo.

## Créditos (fork GPL)

RupeeX es un fork público bajo GPL del host de compatibilidad nativa **Banana Native** (construido sobre **nxnative**, de moceure / seedds) y de sus herramientas de empaquetado y traducción de shaders. El código de ese proyecto se conserva con sus avisos de copyright y su historial (`docs/historial-upstream.md`, `android/NOTICE.md`); las rutas internas del motor (`dm/peanuts/`, símbolos `pn_*`) se mantienen porque el CMake y las herramientas las importan así. Todo lo que ve el usuario —importador, agrupación de archivos separados, interfaz, portadas, kits firmados y distribución— es trabajo de **RupeeX**.

## License
The project is licensed GPL-3.0-or-later. Bundled components keep their own licenses: see android/NOTICE.md and dm/third_party/README.md.
