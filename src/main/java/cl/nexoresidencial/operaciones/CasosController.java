package cl.nexoresidencial.operaciones;

import cl.nexoresidencial.core.Access;
import cl.nexoresidencial.core.Actor;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

@RestController
@RequestMapping("/api/v1")
public class CasosController {
    private static final DateTimeFormatter FECHA = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm");
    private static final String PRIORIDADES = "Baja|Normal|Alta|Urgente";
    private static final Set<String> TERMINADOS = Set.of("Resuelto", "Rechazado", "Cerrado");
    private static final String VISIBILIDAD = """
        WHERE c.edificio_id=? AND ((? AND c.tipo='Incidente') OR (NOT ? AND c.tipo<>'Incidente'))
          AND (? OR (c.autor_id=? AND EXISTS (
            SELECT 1 FROM residente r JOIN unidad u ON u.id=r.unidad_id AND u.edificio_id=r.edificio_id
             WHERE r.edificio_id=c.edificio_id AND r.unidad_id=c.unidad_id
               AND r.usuario_id=c.autor_id AND r.activo AND u.activo)))
        """;

    private final Access access;
    private final JdbcTemplate db;

    public CasosController(Access access, JdbcTemplate db) {
        this.access = access;
        this.db = db;
    }

    @GetMapping("/solicitudes")
    @Transactional(readOnly=true)
    public List<Map<String, Object>> solicitudes() {
        return listar(access.require("ADMIN", "RESIDENTE"), false);
    }

    @GetMapping("/incidentes")
    @Transactional(readOnly=true)
    public List<Map<String, Object>> incidentes() {
        return listar(access.require("ADMIN", "CONSERJE"), true);
    }

    private List<Map<String, Object>> listar(Actor actor, boolean incidente) {
        Object[] filtros = {actor.buildingId(), incidente, incidente, !"RESIDENTE".equals(actor.role()), actor.userId()};
        var filas = db.queryForList("""
            SELECT c.id,c.titulo,c.tipo,c.categoria,c.prioridad,c.descripcion,c.estado,c.fecha,c.turno,
                   c.creado_en AS creadoEn,c.actualizado_en AS actualizadoEn,a.nombre AS autor,
                   CASE WHEN u.id IS NULL THEN 'Área común' ELSE CONCAT(t.nombre,' · ',u.numero) END AS unidad
              FROM caso c JOIN usuario a ON a.id=c.autor_id
              LEFT JOIN unidad u ON u.id=c.unidad_id AND u.edificio_id=c.edificio_id
              LEFT JOIN torre t ON t.id=u.torre_id AND t.edificio_id=u.edificio_id
            """ + VISIBILIDAD + " ORDER BY c.actualizado_en DESC,c.id DESC", filtros);

        // Aplicar la misma autorización al historial, sin consultas por cada ticket
        // ni el recorte de texto que puede introducir GROUP_CONCAT en MySQL.
        Map<Long, StringJoiner> historial = new HashMap<>();
        db.query("""
            SELECT h.caso_id,h.fecha,a.nombre,h.estado,h.prioridad,h.comentario
              FROM caso c JOIN caso_respuesta h ON h.caso_id=c.id AND h.edificio_id=c.edificio_id
              JOIN usuario a ON a.id=h.autor_id
            """ + VISIBILIDAD + " ORDER BY h.id", rs -> {
                historial.computeIfAbsent(rs.getLong("caso_id"), key -> new StringJoiner("\n\n"))
                    .add(FECHA.format(rs.getObject("fecha", LocalDateTime.class)) + " · " + rs.getString("nombre")
                            + " · " + rs.getString("estado") + " · " + rs.getString("prioridad")
                            + "\n" + rs.getString("comentario"));
            }, filtros);
        for (var fila : filas) {
            var cadena = historial.get(((Number) fila.get("id")).longValue());
            fila.put("historial", cadena == null ? "Sin respuestas todavía." : cadena.toString());
        }
        return filas;
    }

    public record NuevaSolicitud(@Positive long unidadId,
            @NotBlank @Pattern(regexp="Solicitud|Reclamo") String tipo,
            @NotBlank @Pattern(regexp="Ruido|Limpieza|Ascensor|Seguridad|Estacionamiento|Espacios comunes|Mantención|Otro") String categoria,
            @NotBlank @Size(max=120) String titulo,
            @NotBlank @Size(max=3000) String descripcion) {}

    @PostMapping("/solicitudes")
    @Transactional
    public Map<String, Long> abrir(@Valid @RequestBody NuevaSolicitud solicitud) {
        Actor actor = access.require("RESIDENTE");
        access.unit(actor, solicitud.unidadId());
        return crear(actor, solicitud.unidadId(), solicitud.tipo(), solicitud.categoria(), "Normal",
                solicitud.titulo(), solicitud.descripcion(), null, "Pendiente", access.now());
    }

    public record NuevoIncidente(@Positive Long unidadId, LocalDateTime fecha,
            @NotBlank @Pattern(regexp="Mañana|Tarde|Noche") String turno,
            @NotBlank @Pattern(regexp="Seguridad|Daños|Ruido|Vehículos|Objetos perdidos|Otro") String categoria,
            @NotBlank @Pattern(regexp=PRIORIDADES) String prioridad,
            @NotBlank @Size(max=120) String titulo,
            @NotBlank @Size(max=3000) String descripcion) {}

    @PostMapping("/incidentes")
    @Transactional
    public Map<String, Long> registrar(@Valid @RequestBody NuevoIncidente incidente) {
        Actor actor = access.require("ADMIN", "CONSERJE");
        if (incidente.unidadId() != null) access.unit(actor, incidente.unidadId());
        var ahora = access.now();
        var fecha = incidente.fecha() == null ? ahora : incidente.fecha();
        if (fecha.isAfter(ahora) || fecha.getYear() < 1000) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Revisa la fecha del incidente. No puede ser futura.");
        }
        return crear(actor, incidente.unidadId(), "Incidente", incidente.categoria(), incidente.prioridad(),
                incidente.titulo(), incidente.descripcion(), incidente.turno(), "Abierto", fecha);
    }

    private Map<String, Long> crear(Actor actor, Long unidad, String tipo, String categoria, String prioridad,
                                  String titulo, String descripcion, String turno, String estado, LocalDateTime fecha) {
        var ahora = access.now();
        long id = access.insert("""
            INSERT INTO caso(edificio_id,unidad_id,autor_id,tipo,categoria,prioridad,titulo,descripcion,turno,
                             estado,fecha,creado_en,actualizado_en)
            VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)
            """, actor.buildingId(), unidad, actor.userId(), tipo, categoria, prioridad, titulo.strip(),
                descripcion.strip(), turno, estado, fecha, ahora, ahora);
        access.audit(actor, "Registrar", tipo, id, estado + " · " + prioridad);
        if (!"ADMIN".equals(actor.role())) {
            access.notifyRole(actor.buildingId(), "ADMIN", "Nuevo registro en " +
                    ("Incidente".equals(tipo) ? "bitácora" : "solicitudes"),
                    tipo + " #" + id + " · " + categoria + " · Prioridad " + prioridad);
        }
        return Map.of("id", id);
    }

    public record Respuesta(
            @NotBlank @Pattern(regexp="Pendiente|En revisión|En proceso|Resuelto|Rechazado|Cerrado") String estado,
            @NotBlank @Pattern(regexp=PRIORIDADES) String prioridad,
            @NotBlank @Size(max=2000) String comentario) {}

    public record Seguimiento(
            @NotBlank @Pattern(regexp="Abierto|En seguimiento|Cerrado") String estado,
            @NotBlank @Pattern(regexp=PRIORIDADES) String prioridad,
            @NotBlank @Size(max=2000) String comentario) {}

    public record Comentario(@NotBlank @Size(max=2000) String comentario) {}

    @PostMapping("/solicitudes/{id}/responder")
    @Transactional
    public Map<String, Long> responder(@PathVariable long id, @Valid @RequestBody Respuesta respuesta) {
        return actualizar(access.require("ADMIN"), id, false, respuesta.estado(), respuesta.prioridad(),
                respuesta.comentario(), false);
    }

    @PostMapping("/solicitudes/{id}/comentar")
    @Transactional
    public Map<String, Long> comentar(@PathVariable long id, @Valid @RequestBody Comentario datos) {
        return actualizar(access.require("RESIDENTE"), id, false, null, null, datos.comentario(), false);
    }

    @PostMapping("/solicitudes/{id}/reabrir")
    @Transactional
    public Map<String, Long> reabrir(@PathVariable long id, @Valid @RequestBody Comentario datos) {
        return actualizar(access.require("ADMIN", "RESIDENTE"), id, false, "Pendiente", null,
                datos.comentario(), true);
    }

    @PostMapping("/incidentes/{id}/seguimiento")
    @Transactional
    public Map<String, Long> seguimiento(@PathVariable long id, @Valid @RequestBody Seguimiento datos) {
        return actualizar(access.require("ADMIN", "CONSERJE"), id, true, datos.estado(), datos.prioridad(),
                datos.comentario(), false);
    }

    @PostMapping("/incidentes/{id}/reabrir")
    @Transactional
    public Map<String, Long> reabrirIncidente(@PathVariable long id, @Valid @RequestBody Comentario datos) {
        return actualizar(access.require("ADMIN", "CONSERJE"), id, true, "Abierto", null,
                datos.comentario(), true);
    }

    private Map<String, Long> actualizar(Actor actor, long id, boolean incidente, String estado, String prioridad,
                                        String comentario, boolean reabrir) {
        boolean personal = !"RESIDENTE".equals(actor.role());
        var filas = db.queryForList("""
            SELECT c.autor_id,c.tipo,c.estado,c.prioridad FROM caso c
            """ + VISIBILIDAD + " AND c.id=? FOR UPDATE",
                actor.buildingId(), incidente, incidente, personal, actor.userId(), id);
        if (filas.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "El caso no está disponible.");
        }
        var caso = filas.getFirst();
        String anterior = (String) caso.get("estado");
        if (TERMINADOS.contains(anterior) != reabrir) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "El estado del caso ha cambiado. Actualiza la lista antes de continuar.");
        }
        String tipo = (String) caso.get("tipo");
        if (estado == null) estado = anterior;
        if (prioridad == null) prioridad = (String) caso.get("prioridad");
        var ahora = access.now();
        db.update("""
            INSERT INTO caso_respuesta(edificio_id,caso_id,autor_id,fecha,estado,prioridad,comentario)
            VALUES(?,?,?,?,?,?,?)
            """, actor.buildingId(), id, actor.userId(), ahora, estado, prioridad, comentario.strip());
        db.update("""
            UPDATE caso SET estado=?,prioridad=?,actualizado_en=? WHERE edificio_id=? AND id=?
            """, estado, prioridad, ahora, actor.buildingId(), id);
        access.audit(actor, reabrir ? "Reabrir" : "Responder", tipo, id,
                anterior + " → " + estado + " · " + prioridad);
        String aviso = tipo + " #" + id + " · " + estado;
        if (!personal || actor.role().equals("CONSERJE")) {
            access.notifyRole(actor.buildingId(), "ADMIN", "Actualización de caso", aviso);
        } else {
            long autor = ((Number) caso.get("autor_id")).longValue();
            if (autor != actor.userId()) access.notify(actor.buildingId(), autor, "Actualización de caso", aviso);
        }
        return Map.of("id", id);
    }
}
