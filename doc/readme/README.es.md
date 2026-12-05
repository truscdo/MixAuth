# MixAuth

[English](../../README.md) | [简体中文](README.zh.md) | Español | [Português (Brasil)](README.pt-br.md) | [Русский](README.ru.md)

Añade autenticación de inicio de sesión a los servidores de NeoForge que se ejecutan en modo sin conexión (offline).

Características principales:

- Distingue automáticamente entre jugadores premium y jugadores offline durante el handshake de inicio de sesión.
- Para los jugadores premium, este mod ofrece en un servidor en modo offline la misma experiencia de inicio de sesión, la misma seguridad de verificación de cuenta y el mismo cifrado del tráfico que en un servidor en modo en línea.
- Para los jugadores offline, ofrece registro e inicio de sesión estándar con contraseña: antes de la autenticación restringe el movimiento, bloquea las interacciones y el chat y oculta el inventario real, a la vez que proporciona almacenamiento seguro de contraseñas, protección contra fuerza bruta e inicio de sesión sin contraseña por tiempo limitado.

## Entorno

Cada archivo JAR está orientado a su versión específica de Minecraft.

| Minecraft | NeoForge | Java |
| --- | --- | --- |
| `1.21.1` | `21.1.1+` | `21+` |
| `1.21.5` | `21.5.74+` | `21+` |
| `1.21.8` | `21.8.9+` | `21+` |
| `1.21.11` | `21.11.42+` | `21+` |
| `26.1.2` | `26.1.2.71+` | `25+` |
| `26.2` | `26.2.0.57+` | `25+` |
| `26.3` | `26.3.0.76+` | `25+` |

## Características

### 1. Selección automática del modo de inicio de sesión

- Cuando un jugador se une por primera vez, el mod determina automáticamente si debe usar el modo en línea o el modo offline y guarda el resultado en la lista de jugadores conocidos. Este paso se realiza durante el handshake al unirse al servidor, de forma imperceptible para el jugador.
- En los inicios de sesión posteriores, el mod selecciona el modo de inicio de sesión según esa lista. Los jugadores premium se autentican durante el handshake, mientras que los jugadores offline se registran o inician sesión dentro del servidor.
- Los administradores pueden usar `auth remove <UUID|nombreDeUsuario>` para eliminar todos los datos almacenados de un jugador: su entrada en la lista de jugadores conocidos, su contraseña offline, sus registros de bloqueo y sus registros de inicio sin contraseña. La próxima vez que se una, el mod lo tratará como un jugador nuevo.

### 2. Autenticación de jugadores premium

- Cuando un jugador se conecta al servidor, el mod inicia activamente el handshake en modo en línea y verifica la sesión del jugador con Mojang durante la fase de handshake.
- Si la verificación tiene éxito, el jugador entra con su identidad de cuenta autenticada; si falla, se rechaza su conexión al servidor, ofreciendo la misma experiencia que un servidor en modo en línea.
- Los jugadores premium autenticados utilizan su UUID de modo en línea en lugar del UUID generado por el servidor en modo offline. Esto permite que los mods que dependen de UUID en línea, como Figura y FTB Chunks, así como las skins oficiales de la cuenta, funcionen correctamente.

### 3. Registro e inicio de sesión con contraseña para jugadores offline

- Los jugadores offline no registrados pueden usar `register <contraseña> <confirmarContraseña>` para registrarse al entrar por primera vez.
- Los jugadores offline registrados pueden usar `login <contraseña>` para iniciar sesión.
- Los jugadores que ya están dentro del juego pueden usar `auth changepassword <contraseña> <confirmarContraseña>` para cambiar su contraseña offline.

### 4. Ventana sin contraseña para jugadores offline

- Después de que un jugador offline registrado inicia sesión correctamente, el mod guarda un registro de inicio de sesión confiable para la combinación de su UUID de cuenta y su dirección IP.
- El jugador puede volver a iniciar sesión sin introducir contraseña si utiliza el mismo UUID y la misma dirección IP dentro de la ventana de tiempo configurada. Establece la ventana en `0` para desactivar el inicio de sesión sin contraseña.
- Protección contra colisión de IP: si una dirección IP se asocia con múltiples UUID dentro de esa ventana, todos esos UUID pierden la elegibilidad para iniciar sesión sin contraseña y deben usar una contraseña en su lugar.

### 5. Restricciones antes de la autenticación de jugadores offline

Hasta que un jugador offline se registre o inicie sesión, permanece en estado de espera de autenticación. Durante este tiempo, el mod:

- Cambia al jugador al modo espectador.
- Fija al jugador en su posición actual y le aplica continuamente el efecto de Ceguera.
- Envía una vista de inventario vacía para ocultar el contenido real del inventario.
- Bloquea el chat, los ataques, la interacción con bloques, la apertura de contenedores, soltar objetos y otras acciones de juego.
- Solo permite usar los comandos de autenticación `register` y `login`.

### 6. Mecanismos de seguridad

- **Almacenamiento con hash BCrypt con sal**: Las contraseñas offline se guardan en la base de datos como hashes BCrypt con sal, nunca en texto plano. Cada hash usa una sal aleatoria nueva. El factor de coste es configurable y por defecto es 12.
- **Límites de longitud de contraseña**: El registro, el cambio de contraseña y la asignación de contraseñas por administradores aplican las mismas comprobaciones de longitud mínima y máxima.
- **Lista negra de contraseñas**: Las contraseñas débiles comunes incluidas en la lista negra se rechazan mediante coincidencia sin distinguir mayúsculas de minúsculas. El archivo de lista negra se crea automáticamente en el primer inicio y los administradores pueden editarlo directamente con una contraseña por línea.
- **Límites de intentos de inicio de sesión y bloqueos temporales**: Al alcanzar el número máximo de intentos de contraseña incorrectos durante una misma sesión pendiente de inicio de sesión, se desconecta al jugador y se bloquea temporalmente el inicio de sesión offline para esa cuenta, limitando los intentos repetidos. Tanto el límite de intentos como la duración del bloqueo son configurables.
- **Tiempo de espera de inicio de sesión**: Los jugadores offline registrados deben iniciar sesión dentro del límite de tiempo configurado o serán desconectados, evitando que permanezcan indefinidamente en estado pendiente de autenticación.
- **Invalidación de registros de inicio sin contraseña**: Cuando un jugador cambia su contraseña offline o un administrador la restablece, se eliminan sus registros de inicio de sesión confiables existentes para evitar que se reutilicen en inicios sin contraseña.

### 7. Comandos adicionales de gestión de la lista blanca

En modo offline (`online-mode=false`), el comando nativo `/whitelist` del servidor presenta un defecto evidente que hace muy difícil mantener un servidor offline con la lista blanca activada:

- **Se consulta primero el UUID de Mojang**: Incluso con el servidor en modo offline, el comando nativo `/whitelist add <jugador>` sigue consultando primero a Mojang por la red para obtener el UUID premium (o utiliza la caché local `usercache.json`). Cuando el nombre de un jugador offline coincide con el de cualquier cuenta premium real, la lista blanca nativa guarda por error el UUID premium, de modo que el jugador offline queda «añadido a la lista blanca» pero sigue siendo rechazado al entrar porque su UUID offline no coincide.

MixAuth ofrece un comando independiente de gestión de la lista blanca para administradores, `/auth whitelist`, con el que el administrador especifica explícitamente el modo de identidad (`ONLINE` / `OFFLINE`) y edita y guarda directamente el `whitelist.json` nativo. Es totalmente compatible con el mecanismo nativo `/whitelist on|off|reload` y con el flujo de handshake de inicio de sesión.

## Configuración

### Archivo de configuración

- El archivo de configuración se encuentra en `config/mixauth-server.toml`.
- NeoForge carga este archivo desde el directorio global `config/` siguiendo sus reglas de configuración `COMMON` (`LOCAL` en 26.3+).
- Recomendamos reiniciar el servidor después de modificar la configuración para asegurar que todos los ajustes de autenticación actualizados surtan efecto.

### Configuración predeterminada

```toml
[database]
path = "mixauth/mixauth"

[offline_login]
max_login_attempts = 3
temporary_block_minutes = 5
trusted_login_window_hours = 24
login_timeout_minutes = 5
prompt_interval_seconds = 5
bcrypt_cost = 12
min_password_length = 1
max_password_length = 72
password_blacklist_path = "mixauth/password_blacklist.txt"
unicode_username_policy = "BLOCK"
unicode_password_policy = "ALLOW"

[online_validation]
connect_timeout_seconds = 10
request_timeout_seconds = 10
pending_handshake_ttl_seconds = 120
fallback_on_rate_limit = true
rate_limit_cooldown_seconds = 30

[localization]
default_language = "en_us"
auto_detect_player_language = true

[logging]
level = "INFO"
debug_to_info = false
audit_login = true
```

### Opciones clave de configuración

| Opción | Descripción |
| --- | --- |
| `database.path` | Ruta base de la base de datos H2. Las rutas relativas se resuelven respecto al directorio raíz del servidor. Por defecto crea `mixauth/mixauth.mv.db`. |
| `offline_login.max_login_attempts` | Número máximo de intentos de contraseña incorrectos permitidos cada vez que un jugador espera iniciar sesión. |
| `offline_login.temporary_block_minutes` | Duración del bloqueo temporal impuesto cuando se alcanza el número máximo de intentos de contraseña incorrectos. |
| `offline_login.trusted_login_window_hours` | Ventana de inicio de sesión sin contraseña para el mismo UUID y la misma dirección IP. |
| `offline_login.login_timeout_minutes` | Límite de tiempo para que un jugador offline registrado inicie sesión mientras espera autenticación. |
| `offline_login.prompt_interval_seconds` | Intervalo entre avisos repetidos de registro o inicio de sesión mientras espera autenticación. |
| `offline_login.bcrypt_cost` | Factor de coste de BCrypt utilizado para generar el hash de las contraseñas offline. |
| `offline_login.min_password_length` | Longitud mínima de contraseña en caracteres Unicode (por defecto 1, rango 1–72). BCrypt rechaza contraseñas de más de 72 bytes UTF-8. |
| `offline_login.max_password_length` | Longitud máxima de contraseña en caracteres Unicode (por defecto 72, rango 1–72). BCrypt rechaza contraseñas de más de 72 bytes UTF-8. |
| `offline_login.password_blacklist_path` | Ruta al archivo externo de lista negra de contraseñas. Usa una contraseña por línea; las líneas que comienzan con `#` son comentarios. Si falta en el primer inicio, el mod lo crea automáticamente desde los recursos incluidos. Las rutas relativas se resuelven respecto al directorio raíz del servidor. Por defecto crea `mixauth/password_blacklist.txt`. |
| `offline_login.unicode_username_policy` | Política para nombres de usuario offline no ASCII (`ALLOW`, `LEGACY_ONLY` o `BLOCK`, por defecto `BLOCK`). `BLOCK` restringe el acceso a ASCII imprimible vanilla (`StringUtil.isValidPlayerName`); `LEGACY_ONLY` solo permite cuentas ya registradas en `offline_users` que pasen el filtro de seguridad Unicode; `ALLOW` acepta nombres Unicode seguros de 1–16 unidades UTF-16. Nota: no se aplica normalización NFC (NFD frente a NFC entre dispositivos puede generar UUID offline distintos), los comandos vanilla como `/tp` o `/ban` requieren `@a[name="..."]` o UUID, y el filtrado de caracteres no evita por completo la suplantación por homóglifos. |
| `offline_login.unicode_password_policy` | Política para contraseñas offline no ASCII (`ALLOW`, `LEGACY_ONLY` o `BLOCK`, por defecto `ALLOW`). `ALLOW` permite contraseñas Unicode en todos los comandos; `LEGACY_ONLY` exige ASCII imprimible (`0x21`–`0x7E`) en `/register`, `/auth changepassword` y `/auth setpassword`, manteniendo compatibilidad con contraseñas Unicode existentes en `/login`; `BLOCK` también exige ASCII imprimible en `/login`. |
| `online_validation.connect_timeout_seconds` | Tiempo de espera al conectar con los servicios de Mojang. |
| `online_validation.request_timeout_seconds` | Tiempo de espera para solicitudes a los servicios de Mojang. |
| `online_validation.pending_handshake_ttl_seconds` | Tiempo que se conserva un handshake en modo en línea pendiente durante el inicio de sesión. |
| `online_validation.fallback_on_rate_limit` | Indica si se debe activar el fallback cuando los servicios de Mojang devuelven HTTP 429 por límite de tasa (por defecto `true`). Si está activado, los UUID offline confirmados localmente pasan a la autenticación offline con normalidad y los UUID desconocidos pasan directamente al handshake en modo en línea; si está desactivado (`false`), se desconecta al jugador inmediatamente ante un 429. |
| `online_validation.rate_limit_cooldown_seconds` | Tiempo base de enfriamiento en segundos tras un HTTP 429 en la consulta previa de perfil cuando `fallback_on_rate_limit` está activado y falta `Retry-After` (por defecto `30`, rango `0`–`600`). Los 429 consecutivos aplican retroceso exponencial hasta `max(base, 300)`s; `0` desactiva la caché de enfriamiento. |
| `localization.default_language` | Idioma predeterminado de los avisos. Valores admitidos: `zh_cn`, `en_us`, `es_es`, `pt_br`, `ru_ru`. |
| `localization.auto_detect_player_language` | Indica si se deben mostrar los avisos en el idioma del cliente del jugador tras iniciar sesión, cuando ese idioma esté admitido. |
| `logging.level` | Umbral de registro a nivel de módulo de MixAuth (`OFF` / `ERROR` / `WARN` / `INFO` / `DEBUG`, por defecto `INFO`). Las llamadas de registro por debajo del umbral se suprimen; con el valor predeterminado `INFO` solo se emiten el resumen de inicio y los avisos de anomalías, y el flujo habitual de inicio de sesión permanece silencioso. Puede sobrescribirse con la propiedad JVM `-Dmixauth.log_level=<LEVEL>`. |
| `logging.debug_to_info` | Cuando `logging.level = "DEBUG"`, indica si se debe añadir el prefijo `[DEBUG]` a los registros de diagnóstico `DEBUG` y emitirlos con el nivel `INFO` subyacente (por defecto `false`), de modo que los administradores puedan diagnosticar directamente en la consola y en `latest.log` sin modificar `log4j2.xml`. |
| `logging.audit_login` | Indica si se debe emitir un único registro de auditoría `INFO` conciso cuando un jugador completa finalmente la autenticación y entra al juego (por defecto `true`), registrando el nombre de usuario y el método de autenticación (`ONLINE`, o `OFFLINE` con `password` / `trusted` / `register`). |

Notas adicionales:

- El idioma del jugador no puede determinarse de forma fiable durante el handshake, por lo que esta fase utiliza siempre `localization.default_language`.
- El servidor genera siempre los UUID de los jugadores offline a partir del nombre de usuario calculando el hash de `OfflinePlayer:<nombreDeUsuario>`, asegurando que el mismo nombre de usuario reciba el mismo UUID en cada inicio de sesión.
- Cambiar una contraseña offline o hacer que un administrador la restablezca borra los registros de inicio de sesión confiables existentes.
- Cuando la API de servicios de Mojang (limitada por Mojang a unas 200 solicitudes por IP cada 2 minutos) activa la limitación de tasa HTTP 429 y `fallback_on_rate_limit` está activado (activado por defecto), tanto los jugadores habituales ya guardados como los jugadores premium pueden iniciar sesión con normalidad; únicamente algunos jugadores offline nuevos que utilicen UUID desconocidos no estándar (como UUID aleatorios) pasarán al handshake en modo en línea y serán rechazados en la fase de verificación, sin añadirse a la lista de jugadores conocidos, y podrán entrar en modo offline con normalidad una vez finalice la limitación de tasa.

## Comandos

### Comandos de jugador

| Comando | Descripción |
| --- | --- |
| `register <contraseña> <confirmarContraseña>` | Establece una contraseña offline por primera vez. Los jugadores que ya están en el juego pero aún no han establecido una contraseña offline también pueden usar este comando para crearla. |
| `login <contraseña>` | Inicia sesión usando tu contraseña offline. |
| `auth changepassword <contraseña> <confirmarContraseña>` | Cambia tu contraseña offline. |

### Comandos de administrador

| Comando | Descripción |
| --- | --- |
| `auth setpassword <UUID\|nombreDeUsuario> <contraseña> <confirmarContraseña>` | Establece o restablece la contraseña offline del jugador especificado. Si el nombre contiene caracteres no ASCII o espacios, enciérralo entre comillas (por ejemplo, `"Jugador Uno"`); el autocompletado con Tab añade comillas automáticamente. |
| `auth remove <UUID\|nombreDeUsuario>` | Elimina todos los datos almacenados del jugador especificado: su entrada en la lista de jugadores conocidos, contraseña offline, registros de bloqueo y registros de inicio sin contraseña. La próxima vez que se una, el mod lo tratará como un jugador nuevo. Si el nombre contiene caracteres no ASCII o espacios, enciérralo entre comillas; el autocompletado con Tab añade comillas automáticamente. |
| `auth whitelist add <ONLINE\|OFFLINE> <nombreDeUsuario>` | Añade un jugador a la lista blanca nativa con el modo de identidad indicado (premium `ONLINE` u offline `OFFLINE`), evitando el `usercache.json` nativo y los conflictos de suplantación de nombres premium. Si el nombre contiene caracteres no ASCII, enciérralo entre comillas dobles (por ejemplo, `"José"`). |
| `auth whitelist remove <ONLINE\|OFFLINE> <UUID\|nombreDeUsuario>` | Elimina con precisión una entrada de la lista blanca nativa con el modo de identidad indicado; si no encuentra ninguna entrada `ONLINE` en local, consulta automáticamente el UUID actual en la API de Mojang (para admitir cambios de nombre premium); el autocompletado con Tab se aísla por modo y escapa automáticamente los nombres no ASCII. |
| `auth whitelist list` | Muestra todos los jugadores de la lista blanca nativa e indica con su UUID si cada entrada es premium (`ONLINE`) u offline (`OFFLINE`), según el UUID offline estándar. |

## Compilación

```powershell
./matrix-build.bat
```

En Linux / macOS:

```bash
./matrix-build.sh
```

Los artefactos compilados se guardan en `dist/` por defecto.
