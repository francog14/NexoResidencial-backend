# NexoResidencial

Aplicación para comunidades de Chile. Spring Boot usa Java 25, sesiones del servidor, Spring Security, JPA para la identidad, JDBC para la operación y Flyway para MySQL. Los módulos comparten una transacción cuando una operación debe registrar sus datos, su auditoría y sus avisos.

## Demostración local en Windows

Mantén los dos repositorios en la misma carpeta. Necesitas Java 25 o 26, Node 24, PowerShell 7 y MySQL Server 8.0 instalado. El script busca los binarios en `C:\Program Files\MySQL\MySQL Server 8.0\bin`. Puedes pasar otra carpeta con `-MySQL`. Desde este repositorio ejecuta lo siguiente.

```powershell
Push-Location ..\NexoResidencial-frontend
npm.cmd ci
npm.cmd run build
Pop-Location
.\mvnw.cmd package
.\demo.ps1
```

Abre [la demo](http://localhost:8080). La contraseña de las cuatro cuentas ficticias es `ParqueDemo!2026`.

| Correo | Permisos |
|---|---|
| admin@nexo.test | Configuración y operación de Parque Andino |
| conserje@nexo.test | Ingresos, paquetes, vehículos, bitácora y consultas |
| residente@nexo.test | Departamento 101 de la Torre A |
| super@nexo.test | Creación de edificios y gestión de licencias |

Para cerrar los procesos de la demo usa `.\demo.ps1 -Action Stop`. El script inicializa una instancia local independiente en 127.0.0.1, puerto 33317. Conserva los datos y credenciales generados en `.nexo-demo`, fuera de Git. El servicio MySQL preexistente y su esquema quedan separados. La primera ejecución crea registros de ejemplo. No se reponen al reiniciar. Reserva el perfil demo para datos ficticios. Los registros de arranque quedan en `.nexo-demo/app.log`, `.nexo-demo/err.log` y `.nexo-demo/mysqld.log`.

Para iterar en Angular puedes usar `npm.cmd start` en el frontend mientras esté activo este backend. El proxy de desarrollo envía las solicitudes locales a 8080. Para actualizar el ejecutable detén la demo, compila y vuelve a iniciarla. El service worker puede necesitar una segunda carga después de recibir una nueva versión.

## Operación diaria

1. **Alta inicial.** Desde la cuenta global crea el edificio con la dirección y el correo de administración. Usa una contraseña inicial única para una cuenta nueva y comunícala por un canal privado. Si la cuenta existe, la contraseña no cambia. La cuenta global no consulta las visitas ni las encomiendas de las comunidades.
2. **Comunidad.** Crea torres, departamentos y espacios de visita. Registra el personal y luego los residentes. Una residencia puede existir sin usuario. Activa la cuenta para que el residente ingrese a la aplicación y habilita por separado si puede autorizar visitas. Cuando cambie el ocupante finaliza la residencia para retirar su acceso a esa unidad. La desactivación de un departamento requiere cerrar primero sus residencias.
3. **Acceso.** Si hay varias membresías, selecciona una comunidad y rol. El menú superior permite cambiar el contexto. En Mi perfil cambia la contraseña. La sesión expira por inactividad tras 30 minutos. Una contraseña nueva invalida las sesiones existentes. Cierra siempre la sesión al cambiar el turno.
4. **Visitas.** El residente puede autorizar un ingreso normal, programarlo o crear una autorización frecuente. Para una frecuencia de lunes a viernes usa `1,2,3,4,5` y una franja horaria dentro del mismo día. Conserjería verifica el nombre y la autorización antes de registrar el ingreso. Si la comunidad admite aprobación telefónica, documenta quién autorizó y a qué hora. No ingreses RUT ni datos innecesarios.
5. **Estacionamientos.** Para un peatón deja vacíos patente y espacio. Para un vehículo elige ambos. En Ingresos y salidas consulta el límite y registra la salida para liberar la plaza. El servidor calcula por ingreso 420 minutos y un aviso 30 minutos antes por defecto. La configuración se copia al ingresar. Administración puede autorizar una extensión justificada si se habilitó y el plazo sigue vigente. La tarea del servidor revisa vencimientos cada 30 segundos. Revisa el panel al comenzar el turno.
6. **Encomiendas.** Selecciona el departamento, destinatario y empresa. Al entregar, registra quién retiró. El historial conserva la recepción y el cierre. Una devolución o cancelación exige una justificación.
7. **Seguimiento.** El residente crea solicitudes o reclamos. Administración modifica la prioridad y responde. Si se requiere, el caso puede reabrirse. Los incidentes de turno están disponibles para conserjería y administración. En Comunicados puedes programar una publicación, su vencimiento y los destinatarios.
8. **Reportes.** Filtra los listados, consulta el detalle y exporta solo los datos necesarios. Guarda las descargas en un lugar protegido. Auditoría presenta las últimas 1.000 acciones de la comunidad.

## Verificación

- `.\mvnw.cmd verify` ejecuta las pruebas con bases H2 efímeras en modo MySQL. Cubren aislamiento por edificio, permisos, CSRF, recuperación, visitas, estacionamientos, entregas, bitácora y comunicados.
- `npm.cmd test` y `npm.cmd run test:e2e` en el frontend validan los filtros y los recorridos de navegador. Las pruebas de navegador requieren Chrome y la demo local. Crean movimientos ficticios y necesitan V-01 disponible.
- El endpoint `GET /api/v1/salud` verifica que el servidor pueda consultar la base. La especificación [OpenAPI](docs/openapi.json) incluye 64 operaciones en 52 rutas.
- Para integrar un cliente conserva la cookie de sesión. Obtén `token` de `GET /api/v1/auth/csrf` y envíalo como `X-CSRF-TOKEN` en cada POST. Solicita otro token tras ingresar, cambiar de membresía o salir. `GET /api/v1/auth/me` devuelve las membresías autorizadas. Si `role` es nulo usa `POST /api/v1/auth/contexto` con el campo numérico `membershipId`.
- La hora operativa es America/Santiago. Los plazos de vehículos se miden en milisegundos de tiempo transcurrido. Las horas de visitas y publicaciones se ingresan como hora local de Chile continental.

## Instalación de piloto con HTTPS

En un host Linux con Docker Compose coloca ambos repositorios hermanos con los nombres originales. Usa un dominio y certificados reales. El frontend se compila desde el repositorio hermano y Nginx entrega la aplicación y la API en el mismo origen. MySQL y Spring Boot solo exponen puertos dentro de la red Compose.

1. Copia `.env.example` como `.env` y limita sus permisos al operador. Configura secretos largos y distintos, el correo y la clave del primer superadministrador, el origen HTTPS sin barra final en NEXO_URL y la ruta a la carpeta de certificados en TLS_DIR. La carpeta debe contener fullchain.pem y privkey.pem.
2. Completa los datos SMTP y MAIL_FROM para habilitar envío y recuperación. Usa STARTTLS. Prueba el flujo completo con un buzón de pruebas. Los avisos internos se conservan incluso sin proveedor. Los envíos operativos fallidos se reintentan hasta cinco veces. Los enlaces de recuperación son de un solo uso y duran 15 minutos.
3. Ejecuta `docker compose config --quiet` y `docker compose up -d --build`. Comprueba `docker compose ps`, los registros y `/api/v1/salud`. Verifica el certificado y el ingreso. Después del primer arranque retira la clave inicial de administración del entorno y recrea el servicio backend. Cambia la contraseña en la aplicación.
4. Para usar un MySQL gestionado configura DB_URL, DB_USER y DB_PASSWORD. Usa una base vacía o una base ya migrada por esta aplicación, con una copia verificada previa. No marques una base preexistente como migrada sin revisar su estructura.
5. Supervisa la disponibilidad HTTPS, el espacio libre, los errores de correo y el resultado de respaldos. Renueva los certificados antes de su vencimiento. Este diseño usa una instancia del backend con sesiones en memoria. Un reinicio cierra las sesiones.

## Respaldo y recuperación

En el host del piloto instala age y gzip. Conserva la clave privada de recuperación separada del servidor. Monta almacenamiento externo con acceso limitado y prueba una ejecución con la clave pública del destinatario. Programa la siguiente línea con cron usando rutas reales y un destinatario de age válido.

```cron
15 3 * * * BACKUP_DIR=/mnt/respaldo AGE_RECIPIENT=age1... /bin/bash /srv/NexoResidencial-backend/deploy/backup.sh
```

El script cifra el volcado comprimido antes de escribirlo. Comprueba periódicamente la restauración en una base aislada y vacía. Usa una cuenta de pruebas y verifica el nombre del esquema antes de ejecutar.

```bash
set -o pipefail
age -d -i /ruta/clave-privada respaldo.sql.gz.age | gzip -dc | mysql --login-path=restauracion nexo_prueba
```

Verifica las migraciones y los conteos por comunidad antes de aprobar la copia. Define la rotación, la retención de registros y la respuesta ante pérdidas con el responsable del edificio. Antes de incorporar datos reales se requiere validar permisos, protección de información personal, soporte y procedimientos de recuperación con el cliente.

## Alcance

Las escrituras requieren conexión. La PWA guarda los archivos de interfaz. El piloto aplica el límite por ingreso y una extensión autorizada. Quedan fuera el cómputo acumulado diario, los adjuntos y fotografías, comité, QR, notificaciones push, pagos y contabilidad. Las configuraciones disponibles son las expuestas en la pantalla de configuración. La facturación de licencias es externa.
