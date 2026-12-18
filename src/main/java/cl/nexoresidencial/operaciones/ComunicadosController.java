package cl.nexoresidencial.operaciones;

import cl.nexoresidencial.core.Access;
import cl.nexoresidencial.core.Actor;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.*;

@RestController
@RequestMapping("/api/v1/comunicados")
public class ComunicadosController {
    private final Access access;
    private final JdbcTemplate db;

    // La consulta del panel y la generación de avisos usan la misma regla.
    private static final String INCLUIDO = """
        (c.destino='Todo el edificio' OR (c.destino='Torre' AND u.torre_id=c.torre_id)
        OR (c.destino='Departamentos' AND EXISTS (
            SELECT 1 FROM comunicado_unidad cu WHERE cu.edificio_id=c.edificio_id
            AND cu.comunicado_id=c.id AND cu.unidad_id=u.id)))
        """;

    public ComunicadosController(Access access, JdbcTemplate db) {
        this.access = access;
        this.db = db;
    }

    @GetMapping
    public List<Map<String, Object>> listar() {
        Actor actor = access.require("ADMIN", "CONSERJE", "RESIDENTE");
        LocalDateTime ahora = access.now();
        var filas = db.queryForList("""
            SELECT c.id,c.fecha,c.vence,c.titulo,c.mensaje,c.importante,c.destino,t.nombre AS torre,
                   a.nombre AS autor,c.retirado_en AS retiradoEn,c.motivo,
                   CASE WHEN c.retirado_en IS NOT NULL THEN 'Retirado'
                        WHEN c.fecha>? THEN 'Programado'
                        WHEN c.vence<=? THEN 'Vencido'
                        ELSE 'Publicado' END AS estado
              FROM comunicado c JOIN usuario a ON a.id=c.autor_id
              LEFT JOIN torre t ON t.edificio_id=c.edificio_id AND t.id=c.torre_id
             WHERE c.edificio_id=? AND (?='ADMIN' OR
                   (c.retirado_en IS NULL AND c.fecha<=? AND (c.vence IS NULL OR c.vence>?) AND (
                       (?='CONSERJE' AND c.destino='Todo el edificio') OR
                       (?='RESIDENTE' AND EXISTS (
                           SELECT 1 FROM residente r JOIN unidad u ON u.id=r.unidad_id AND u.edificio_id=r.edificio_id
                            WHERE r.edificio_id=c.edificio_id AND r.usuario_id=? AND r.activo AND u.activo AND
            """ + INCLUIDO + "))))) ORDER BY c.importante DESC,c.fecha DESC,c.id DESC",
                ahora, ahora, actor.buildingId(), actor.role(), ahora, ahora, actor.role(), actor.role(), actor.userId());
        if (actor.role().equals("ADMIN")) {
            Map<Long,StringJoiner> destinos = new HashMap<>();
            db.query("""
                SELECT cu.comunicado_id,t.nombre,u.numero FROM comunicado_unidad cu
                JOIN unidad u ON u.edificio_id=cu.edificio_id AND u.id=cu.unidad_id
                JOIN torre t ON t.edificio_id=cu.edificio_id AND t.id=u.torre_id
                WHERE cu.edificio_id=? ORDER BY t.nombre,u.numero
                """, rs -> {
                    destinos.computeIfAbsent(rs.getLong("comunicado_id"), key -> new StringJoiner(", "))
                            .add(rs.getString("nombre") + " · " + rs.getString("numero"));
                }, actor.buildingId());
            for (var fila : filas) {
                var lista = destinos.get(((Number) fila.get("id")).longValue());
                if (lista != null) fila.put("departamentos", lista.toString());
            }
        }
        return filas;
    }

    public record Aviso(@NotBlank @Size(max=120) String titulo, @NotBlank @Size(max=4000) String mensaje,
            @NotBlank @Pattern(regexp="Todo el edificio|Torre|Departamentos") String destino,
            @Positive Long torreId, @Size(max=500) Set<@NotNull @Positive Long> unidades,
            boolean importante, LocalDateTime fecha, LocalDateTime vence) {}

    @PostMapping
    @Transactional
    public Map<String, Long> crear(@Valid @RequestBody Aviso datos) {
        Actor actor = access.require("ADMIN");
        var ahora = access.now();
        var fecha = datos.fecha()==null ? ahora : datos.fecha().withNano(0);
        var vence = datos.vence()==null ? null : datos.vence().withNano(0);
        Access.check(fecha.getYear() >= 1000 && fecha.getYear() <= 9999 &&
                (vence==null || (vence.isAfter(ahora) && vence.isAfter(fecha) && vence.getYear() <= 9999)),
                "El vencimiento debe ser posterior a la publicación y a la hora actual.");
        Long torre = null;
        Set<Long> unidades = Set.of();
        if ("Torre".equals(datos.destino())) {
            torre = datos.torreId();
            Access.check(torre!=null && !db.queryForList("SELECT id FROM torre WHERE edificio_id=? AND id=?",
                    actor.buildingId(), torre).isEmpty(), "Selecciona una torre del edificio.");
        } else if ("Departamentos".equals(datos.destino())) {
            unidades = datos.unidades();
            Access.check(unidades!=null && !unidades.isEmpty(), "Selecciona al menos un departamento.");
            for (long id : unidades) access.unit(actor, id);
        }
        long id = access.insert("""
            INSERT INTO comunicado(edificio_id,autor_id,destino,torre_id,titulo,mensaje,importante,creado_en,fecha,vence)
            VALUES(?,?,?,?,?,?,?,?,?,?)
            """, actor.buildingId(), actor.userId(), datos.destino(), torre, datos.titulo().strip(), datos.mensaje().strip(),
                datos.importante(), ahora, fecha, vence);
        for (long unidad : unidades) {
            db.update("INSERT INTO comunicado_unidad(edificio_id,comunicado_id,unidad_id) VALUES (?,?,?)",
                    actor.buildingId(), id, unidad);
        }
        access.audit(actor, "Crear", "Comunicado", id, datos.destino() + " · " + fecha);
        if (!fecha.isAfter(ahora)) difundir(actor.buildingId(), id, ahora);
        return Map.of("id", id);
    }

    public record Retiro(@NotBlank @Size(max=300) String motivo) {}

    @PostMapping("/{id}/retirar")
    @Transactional
    public Map<String, Long> retirar(@PathVariable long id, @Valid @RequestBody Retiro retiro) {
        Actor actor = access.require("ADMIN");
        int modificados = db.update("""
            UPDATE comunicado SET retirado_en=?,retirado_por=?,motivo=?
             WHERE edificio_id=? AND id=? AND retirado_en IS NULL
            """, access.now(), actor.userId(), retiro.motivo().strip(), actor.buildingId(), id);
        if (modificados != 1) throw new ResponseStatusException(HttpStatus.CONFLICT, "El comunicado no está disponible.");
        access.audit(actor, "Retirar", "Comunicado", id, "Retirado");
        return Map.of("id", id);
    }

    @Scheduled(fixedDelay = 30000)
    @Transactional
    public void publicarPendientes() {
        var ahora = access.now();
        var pendientes = db.queryForList("""
            SELECT c.edificio_id,c.id FROM comunicado c JOIN edificio e ON e.id=c.edificio_id
             WHERE e.activo AND c.aviso_en IS NULL AND c.retirado_en IS NULL AND c.fecha<=?
               AND (c.vence IS NULL OR c.vence>?) ORDER BY c.fecha,c.id LIMIT 20
            """, ahora, ahora);
        for (var pendiente : pendientes) {
            difundir(((Number) pendiente.get("edificio_id")).longValue(), ((Number) pendiente.get("id")).longValue(), ahora);
        }
    }

    private void difundir(long edificio, long id, LocalDateTime ahora) {
        // Una sola transacción reclama el comunicado y encola sus avisos. Si falla, se reintenta.
        if (db.update("""
            UPDATE comunicado SET aviso_en=? WHERE edificio_id=? AND id=? AND aviso_en IS NULL
            AND retirado_en IS NULL AND fecha<=? AND (vence IS NULL OR vence>?)
            """, ahora, edificio, id, ahora, ahora) != 1) return;
        db.update("""
            INSERT INTO aviso(edificio_id,usuario_id,titulo,mensaje,fecha)
            SELECT DISTINCT c.edificio_id,r.usuario_id,'Nuevo comunicado',
                   CASE WHEN c.importante THEN 'Tienes un comunicado importante. Revísalo en el panel.'
                        ELSE 'Hay un nuevo comunicado del edificio. Revísalo en el panel.' END,?
              FROM comunicado c JOIN residente r ON r.edificio_id=c.edificio_id
              JOIN unidad u ON u.id=r.unidad_id AND u.edificio_id=c.edificio_id
              JOIN usuario a ON a.id=r.usuario_id
              JOIN membresia m ON m.usuario_id=r.usuario_id AND m.edificio_id=c.edificio_id
             WHERE c.edificio_id=? AND c.id=? AND r.activo AND u.activo AND a.activo
               AND m.rol='RESIDENTE' AND m.activo AND
            """ + INCLUIDO, ahora, edificio, id);
    }
}
