package cl.nexoresidencial.operaciones;

import cl.nexoresidencial.core.Access;
import cl.nexoresidencial.core.Actor;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/encomiendas")
public class EncomiendasController {
    private final Access access;
    private final JdbcTemplate db;

    public EncomiendasController(Access access, JdbcTemplate db) {
        this.access = access;
        this.db = db;
    }

    @GetMapping
    public List<Map<String, Object>> listar() {
        Actor actor = access.require("ADMIN", "CONSERJE", "RESIDENTE");
        boolean personal = !actor.role().equals("RESIDENTE");
        return db.queryForList("""
            SELECT e.id,e.empresa,e.observaciones,e.fecha,e.estado,r.nombre AS destinatario,
                   CONCAT(t.nombre,' · ',u.numero) AS unidad, inicio.nombre AS recibidoPor,
                   e.retirado_por AS retiradoPor,e.finalizado_en AS finalizadoEn,
                   fin.nombre AS finalizadoPor,e.motivo
              FROM encomienda e
              JOIN residente r ON r.id=e.residente_id AND r.edificio_id=e.edificio_id
              JOIN unidad u ON u.id=e.unidad_id AND u.edificio_id=e.edificio_id
              JOIN torre t ON t.id=u.torre_id AND t.edificio_id=u.edificio_id
              JOIN usuario inicio ON inicio.id=e.recibido_por
              LEFT JOIN usuario fin ON fin.id=e.finalizado_por
             WHERE e.edificio_id=? AND (? OR
                   (r.usuario_id=? AND r.activo AND u.activo AND r.unidad_id=e.unidad_id))
             ORDER BY CASE WHEN e.estado='Recibida' THEN 0 ELSE 1 END,e.fecha DESC,e.id DESC
            """, actor.buildingId(), personal, actor.userId());
    }

    public record Recepcion(@Positive long unidadId, @Positive long residenteId,
                            @NotBlank @Size(max=100) String empresa,
                            @Size(max=500) String observaciones) {}

    @PostMapping
    @Transactional
    public Map<String, Long> recibir(@Valid @RequestBody Recepcion entrega) {
        Actor actor = access.require("ADMIN", "CONSERJE");
        access.unit(actor, entrega.unidadId());
        var residentes = db.queryForList("""
            SELECT usuario_id FROM residente
             WHERE edificio_id=? AND id=? AND unidad_id=? AND activo FOR UPDATE
            """, actor.buildingId(), entrega.residenteId(), entrega.unidadId());
        if (residentes.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Selecciona un residente activo del departamento indicado.");
        }
        long id = access.insert("""
            INSERT INTO encomienda(edificio_id,residente_id,unidad_id,empresa,observaciones,fecha,recibido_por)
            VALUES(?,?,?,?,?,?,?)
            """, actor.buildingId(), entrega.residenteId(), entrega.unidadId(), entrega.empresa().strip(),
                entrega.observaciones(), access.now(), actor.userId());
        access.audit(actor, "Recibir", "Encomienda", id, "Recibida");
        if (residentes.getFirst().get("usuario_id") instanceof Number cuenta) {
            access.notify(actor.buildingId(), cuenta.longValue(), "Encomienda recibida",
                    "Tienes una encomienda para retirar en conserjería.");
        }
        return Map.of("id", id);
    }

    public record Retiro(@NotBlank @Size(max=120) String retiradoPor) {}
    public record Motivo(@NotBlank @Size(max=300) String motivo) {}

    @PostMapping("/{id}/retirar")
    @Transactional
    public Map<String, Long> retirar(@PathVariable long id, @Valid @RequestBody Retiro retiro) {
        return finalizar(id, "Retirada", retiro.retiradoPor().strip(), null);
    }

    @PostMapping("/{id}/devolver")
    @Transactional
    public Map<String, Long> devolver(@PathVariable long id, @Valid @RequestBody Motivo datos) {
        return finalizar(id, "Devuelta", null, datos.motivo().strip());
    }

    @PostMapping("/{id}/cancelar")
    @Transactional
    public Map<String, Long> cancelar(@PathVariable long id, @Valid @RequestBody Motivo datos) {
        return finalizar(id, "Cancelada", null, datos.motivo().strip());
    }

    private Map<String, Long> finalizar(long id, String estado, String persona, String motivo) {
        Actor actor = access.require("ADMIN", "CONSERJE");
        // La condición sobre el estado impide que dos turnos confirmen el mismo retiro.
        int cambios = db.update("""
            UPDATE encomienda
               SET estado=?,retirado_por=?,motivo=?,finalizado_por=?,finalizado_en=?
             WHERE edificio_id=? AND id=? AND estado='Recibida'
            """, estado, persona, motivo, actor.userId(), access.now(), actor.buildingId(), id);
        if (cambios != 1) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Esta encomienda ya no está pendiente de retiro. Actualiza el listado.");
        }
        access.audit(actor, "Finalizar", "Encomienda", id, estado);
        db.queryForList("""
            SELECT r.usuario_id
              FROM encomienda e
              JOIN residente r ON r.id=e.residente_id AND r.edificio_id=e.edificio_id AND r.unidad_id=e.unidad_id
             WHERE e.edificio_id=? AND e.id=? AND r.activo AND r.usuario_id IS NOT NULL
            """, Long.class, actor.buildingId(), id).forEach(cuenta ->
                access.notify(actor.buildingId(), cuenta, "Actualización de encomienda",
                        "El estado de tu encomienda #" + id + " cambió a " + estado + "."));
        return Map.of("id", id);
    }
}
