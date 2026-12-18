package cl.nexoresidencial.visitas;

import cl.nexoresidencial.core.Access;
import cl.nexoresidencial.core.Actor;
import cl.nexoresidencial.visitas.VisitRules.Window;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.*;
import java.util.*;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import static cl.nexoresidencial.core.Access.check;

@RestController
@RequestMapping("/api/v1")
@Transactional
class Visits {
    private final JdbcTemplate db;
    private final Access access;

    Visits(JdbcTemplate db, Access access) {
        this.db = db;
        this.access = access;
    }

    record Pass(@Positive long residenteId, @NotBlank @Size(max=100) String visitante,
            @NotNull @Pattern(regexp="Normal|Programada|Frecuente") String tipo,
            LocalDateTime desde, LocalDateTime hasta, @Size(max=25) String dias,
            @Size(max=500) String nota, @Size(max=300) String aprobacion) {}
    record Entry(@Size(max=20) String patente, @Positive Long espacioId) {}
    record Reason(@NotBlank @Size(max=300) String motivo) {}

    private static final String[] DAYS = {"Lun","Mar","Mié","Jue","Vie","Sáb","Dom"};

    @GetMapping("/visitas")
    public List<Map<String,Object>> list() {
        Actor a = access.require("ADMIN","CONSERJE","RESIDENTE");
        var now = access.now();
        var rows = db.queryForList("""
            SELECT p.id,p.visitante,p.tipo,p.desde,p.hasta,p.dias,p.nota,p.aprobacion,p.estado,p.motivo,
                c.nombre AS creador, r.nombre AS responsable, CONCAT(t.nombre,' · ',u.numero) AS unidad,
                CASE WHEN r.activo AND r.autoriza AND u.activo THEN 1 ELSE 0 END AS habilitado,
                i.id AS ingreso
            FROM permiso_visita p
            JOIN residente r ON r.id=p.residente_id AND r.edificio_id=p.edificio_id
            JOIN unidad u ON u.id=r.unidad_id AND u.edificio_id=r.edificio_id
            JOIN torre t ON t.id=u.torre_id
            JOIN usuario c ON c.id=p.creador_id
            LEFT JOIN ingreso i ON i.permiso_id=p.id AND i.activo=1 AND i.edificio_id=p.edificio_id
            WHERE p.edificio_id=? AND (?<>'RESIDENTE' OR (r.usuario_id=? AND r.activo AND u.activo))
            ORDER BY p.id DESC
            """,a.buildingId(),a.role(),a.userId());
        for (var row : rows) {
            var slot = window(row);
            row.put("desde",slot.start());
            row.put("hasta",slot.end());
            if (slot.weekdays()!=null) {
                row.put("semana",slot.weekdays().chars().sorted()
                    .mapToObj(n->DAYS[n-'1']).collect(Collectors.joining(", ")));
            }
            boolean valid = "Autorizada".equals(row.get("estado"));
            boolean expired = !now.isBefore(slot.end());
            boolean inside = row.remove("ingreso") != null;
            boolean enabled = ((Number)row.remove("habilitado")).intValue()==1;
            row.put("puedeRevocar",valid && !expired);
            row.put("puedeIngresar",valid && enabled && !inside && slot.allows(now));
            if (valid) row.put("estado",inside ? "Ingresada" : expired ? "Vencida" :
                    !enabled ? "Inactiva" : slot.allows(now) ? "Autorizada" : "Programada");
        }
        return rows;
    }

    private static LocalDateTime local(Object value) {
        return value instanceof java.sql.Timestamp ts ? ts.toLocalDateTime() : (LocalDateTime)value;
    }

    private static Window window(Map<String,Object> row) {
        return new Window(local(row.get("desde")),local(row.get("hasta")),(String)row.get("dias"));
    }

    @PostMapping("/visitas")
    public Map<String,Long> create(@Valid @RequestBody Pass f) {
        var a = access.require("RESIDENTE","ADMIN","CONSERJE");
        boolean staff = !a.role().equals("RESIDENTE");
        var hosts = db.queryForList("""
            SELECT r.unidad_id,e.telefono_visita,r.autoriza FROM residente r
            JOIN edificio e ON e.id=r.edificio_id
            WHERE r.edificio_id=? AND r.id=? AND r.activo AND (?<>'RESIDENTE' OR r.usuario_id=?) FOR UPDATE
            """,a.buildingId(),f.residenteId(),a.role(),a.userId());
        if (hosts.isEmpty()) throw Access.denied();
        var host = hosts.getFirst();
        long unit = ((Number)host.get("unidad_id")).longValue();
        access.unit(a,unit);
        check(Boolean.TRUE.equals(host.get("autoriza")),"Este residente no puede autorizar visitas.");
        boolean normal = f.tipo().equals("Normal");
        if (staff) {
            check(Boolean.TRUE.equals(host.get("telefono_visita")),"El edificio no permite autorizaciones por teléfono.");
            check(normal,"Solo residentes pueden programar visitas o autorizar visitas frecuentes.");
            check(f.aprobacion()!=null && !f.aprobacion().isBlank(),"Indica quién aprobó la visita y la hora de confirmación.");
        }
        var now = access.now();
        var start = normal ? now : f.desde();
        var end = normal ? now.atZone(Access.CHILE).plusHours(24).toLocalDateTime() : f.hasta();
        check(start!=null && end!=null && start.getYear()>=1000 && end.getYear()<=9999 && end.isAfter(now),
            "Indica fechas válidas con término en el futuro.");
        boolean frequent = f.tipo().equals("Frecuente");
        check(!frequent || f.dias()!=null,"Indica los días de la semana.");
        var slot = new Window(start.withNano(0),end.withNano(0),frequent ? f.dias() : null);
        long id = access.insert("""
            INSERT INTO permiso_visita(edificio_id,residente_id,creador_id,visitante,tipo,desde,hasta,dias,nota,aprobacion)
            VALUES(?,?,?,?,?,?,?,?,?,?)
            """,a.buildingId(),f.residenteId(),a.userId(),f.visitante().strip(),f.tipo(),
            slot.start(),slot.end(),slot.weekdays(),f.nota(),staff ? f.aprobacion() : null);
        access.audit(a,"Autorización","visita",id,staff ? "Confirmación telefónica" : f.tipo());
        if (staff) access.notifyUnit(a.buildingId(),unit,"Visita autorizada","Se registró una autorización telefónica en conserjería.");
        return Map.of("id",id);
    }

    private Map<String,Object> lock(Actor a, long id) {
        var rows = db.queryForList("""
            SELECT p.desde,p.hasta,p.dias,p.estado,r.unidad_id,e.limite_min,e.aviso_min,e.extension_min,
                CASE WHEN r.activo AND r.autoriza AND u.activo THEN 1 ELSE 0 END AS habilitado
            FROM permiso_visita p
            JOIN residente r ON r.id=p.residente_id AND r.edificio_id=p.edificio_id
            JOIN unidad u ON u.id=r.unidad_id AND u.edificio_id=r.edificio_id
            JOIN edificio e ON e.id=p.edificio_id
            WHERE p.id=? AND p.edificio_id=? AND (?<>'RESIDENTE' OR (r.usuario_id=? AND r.activo AND u.activo))
            FOR UPDATE
            """,id,a.buildingId(),a.role(),a.userId());
        if (rows.isEmpty()) throw Access.denied();
        var pass = rows.getFirst();
        check("Autorizada".equals(pass.get("estado")),"Esta autorización ya está cerrada.");
        return pass;
    }

    private void verify(Map<String,Object> pass, long id, long building) {
        check(((Number)pass.get("habilitado")).intValue()==1,"La autorización ya no está habilitada.");
        check(window(pass).allows(access.now()),"La visita está fuera del horario autorizado.");
        check(db.queryForList("SELECT id FROM ingreso WHERE permiso_id=? AND edificio_id=? AND activo=1 FOR UPDATE",
            id,building).isEmpty(),"La visita ya tiene un ingreso activo.");
    }

    @PostMapping("/visitas/{id}/ingresar")
    public Map<String,Long> enter(@PathVariable long id, @Valid @RequestBody Entry f) {
        var a = access.require("ADMIN","CONSERJE");
        long b = a.buildingId();
        var pass = lock(a,id);
        boolean park = f.espacioId()!=null;
        check(park == (f.patente()!=null && !f.patente().isBlank()),
                "Indica patente y estacionamiento juntos, o deja ambos en blanco.");
        String plate = park ? VisitRules.plate(f.patente()) : null;
        if (park) {
            check(!db.queryForList("SELECT id FROM espacio WHERE id=? AND edificio_id=? AND activo FOR UPDATE",
                f.espacioId(),b).isEmpty(),"El estacionamiento no está disponible.");
            check(db.queryForList("""
                SELECT id FROM ingreso WHERE edificio_id=? AND activo=1 AND (espacio_id=? OR patente=?) FOR UPDATE
                """,b,f.espacioId(),plate).isEmpty(),"El espacio o la patente ya tienen un ingreso activo.");
        }
        verify(pass,id,b);
        long now = System.currentTimeMillis();
        long limit = now + ((Number)pass.get("limite_min")).longValue()*60000;
        long warning = limit - ((Number)pass.get("aviso_min")).longValue()*60000;
        long entry = access.insert("""
            INSERT INTO ingreso(edificio_id,permiso_id,espacio_id,patente,recibio_id,entrada_ms,limite_ms,aviso_ms,extension_max)
            VALUES (?,?,?,?,?,?,?,?,?)
            """,b,id,f.espacioId(),plate,a.userId(),now,park?limit:null,park?warning:null,park?pass.get("extension_min"):null);
        access.audit(a,"Ingreso","ingreso",entry,"Autorización "+id);
        access.notifyUnit(b,((Number)pass.get("unidad_id")).longValue(),"Ingreso de visita",
            "Se registró el ingreso de una visita a tu unidad.");
        return Map.of("id",entry);
    }

    @PostMapping("/visitas/{id}/revocar")
    public Map<String,Long> revoke(@PathVariable long id) {
        return close(access.require("RESIDENTE","ADMIN"),id,"Revocada",null);
    }

    @PostMapping("/visitas/{id}/rechazar")
    public Map<String,Long> reject(@PathVariable long id, @Valid @RequestBody Reason f) {
        return close(access.require("ADMIN","CONSERJE"),id,"Rechazada",f.motivo());
    }

    private Map<String,Long> close(Actor a, long id, String status, String reason) {
        var pass = lock(a,id);
        check(access.now().isBefore(window(pass).end()),"La autorización ya venció.");
        if (reason!=null) verify(pass,id,a.buildingId());
        db.update("UPDATE permiso_visita SET estado=?,motivo=? WHERE id=? AND edificio_id=?",
            status,reason,id,a.buildingId());
        access.audit(a,status,"visita",id,"");
        if (reason!=null) access.notifyUnit(a.buildingId(),((Number)pass.get("unidad_id")).longValue(),
            "Visita rechazada","Revisa el motivo en el detalle de la autorización.");
        return Map.of("id",id);
    }
}
