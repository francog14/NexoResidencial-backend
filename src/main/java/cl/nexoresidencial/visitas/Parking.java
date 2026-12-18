package cl.nexoresidencial.visitas;

import cl.nexoresidencial.core.Access;
import cl.nexoresidencial.core.Actor;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import static cl.nexoresidencial.core.Access.check;

@RestController
@RequestMapping("/api/v1")
@Transactional
class Parking {
    private final JdbcTemplate db;
    private final Access access;
    private static final long MINUTE = 60_000L;

    Parking(JdbcTemplate db, Access access) {
        this.db = db;
        this.access = access;
    }

    record Space(@NotBlank @Size(max=30) String codigo) {}
    record Vehicle(@Positive long residenteId, @NotBlank @Size(max=20) String patente,
            @Size(max=50) String marca, @Size(max=50) String modelo, @Size(max=50) String color) {}
    record Extension(@Positive int minutos, @NotBlank @Size(max=300) String motivo) {}

    private static LocalDateTime date(long ms) {
        return LocalDateTime.ofInstant(Instant.ofEpochMilli(ms),Access.CHILE).withNano(0);
    }

    private static void status(Map<String,Object> row, long now, boolean active) {
        var limit = (Number)row.remove("limite_ms");
        var warning = (Number)row.remove("aviso_ms");
        row.put("limite",limit==null ? null : date(limit.longValue()));
        row.put("alerta",!active || limit==null ? "" : now>=limit.longValue() ? "Vencido" :
            now>=warning.longValue() ? "Por vencer" : "");
    }

    @GetMapping("/espacios")
    public List<Map<String,Object>> spaces() {
        var a = access.require("ADMIN","CONSERJE");
        var rows = db.queryForList("""
            SELECT s.id,s.codigo,s.codigo AS label,i.patente,i.limite_ms,i.aviso_ms,
                CASE WHEN NOT s.activo THEN 'Inactivo' WHEN i.id IS NULL THEN 'Disponible' ELSE 'Ocupado' END AS estado,
                CASE WHEN u.id IS NOT NULL THEN CONCAT(t.nombre,' · ',u.numero) END AS unidad
            FROM espacio s
            LEFT JOIN ingreso i ON i.espacio_id=s.id AND i.edificio_id=s.edificio_id AND i.activo=1
            LEFT JOIN permiso_visita p ON p.id=i.permiso_id AND p.edificio_id=s.edificio_id
            LEFT JOIN residente r ON r.id=p.residente_id AND r.edificio_id=s.edificio_id
            LEFT JOIN unidad u ON u.id=r.unidad_id AND u.edificio_id=s.edificio_id
            LEFT JOIN torre t ON t.id=u.torre_id
            WHERE s.edificio_id=? ORDER BY s.codigo
            """,a.buildingId());
        long now = System.currentTimeMillis();
        rows.forEach(row -> status(row,now,true));
        return rows;
    }

    @PostMapping("/espacios")
    public Map<String,Long> createSpace(@Valid @RequestBody Space f) {
        var a = access.require("ADMIN");
        long id = access.insert("INSERT INTO espacio(edificio_id,codigo) VALUES(?,?)",a.buildingId(),f.codigo().strip());
        access.audit(a,"Alta","espacio",id,"");
        return Map.of("id",id);
    }

    @PostMapping("/espacios/{id}/activar")
    public Map<String,Long> enable(@PathVariable long id) {
        return change(id,true);
    }

    @PostMapping("/espacios/{id}/desactivar")
    public Map<String,Long> disable(@PathVariable long id) {
        return change(id,false);
    }

    private Map<String,Long> change(long id, boolean enabled) {
        var a = access.require("ADMIN");
        if (db.queryForList("SELECT id FROM espacio WHERE edificio_id=? AND id=? FOR UPDATE",a.buildingId(),id).isEmpty())
            throw Access.denied();
        check(db.queryForList("SELECT id FROM ingreso WHERE edificio_id=? AND espacio_id=? AND activo=1 FOR UPDATE",
            a.buildingId(),id).isEmpty(),"Registra la salida del vehículo antes de modificar el espacio.");
        db.update("UPDATE espacio SET activo=? WHERE edificio_id=? AND id=?",enabled,a.buildingId(),id);
        access.audit(a,enabled ? "Activación" : "Baja","espacio",id,"");
        return Map.of("id",id);
    }

    @GetMapping("/vehiculos")
    public List<Map<String,Object>> vehicles() {
        var a = access.require("ADMIN","CONSERJE","RESIDENTE");
        return db.queryForList("""
            SELECT v.id,v.patente,v.marca,v.modelo,v.color,r.nombre AS responsable,CONCAT(t.nombre,' · ',u.numero) AS unidad,
                CASE WHEN v.activo=1 THEN 'Activo' ELSE 'Retirado' END AS estado
            FROM vehiculo v JOIN residente r ON r.id=v.residente_id AND r.edificio_id=v.edificio_id
            JOIN unidad u ON u.id=r.unidad_id AND u.edificio_id=r.edificio_id JOIN torre t ON t.id=u.torre_id
            WHERE v.edificio_id=? AND (?<>'RESIDENTE' OR (r.usuario_id=? AND r.activo AND u.activo))
            ORDER BY v.activo DESC,v.id DESC
            """,a.buildingId(),a.role(),a.userId());
    }

    @PostMapping("/vehiculos")
    public Map<String,Long> addVehicle(@Valid @RequestBody Vehicle f) {
        var a = access.require("ADMIN","RESIDENTE");
        var units = db.queryForList("""
            SELECT unidad_id FROM residente WHERE id=? AND edificio_id=? AND activo
            AND (?<>'RESIDENTE' OR usuario_id=?) FOR UPDATE
            """,Long.class,f.residenteId(),a.buildingId(),a.role(),a.userId());
        if (units.isEmpty()) throw Access.denied();
        access.unit(a,units.getFirst());
        long id = access.insert("""
            INSERT INTO vehiculo(edificio_id,residente_id,patente,marca,modelo,color) VALUES (?,?,?,?,?,?)
            """,a.buildingId(),f.residenteId(),VisitRules.plate(f.patente()),f.marca(),f.modelo(),f.color());
        access.audit(a,"Alta","vehiculo",id,"");
        return Map.of("id",id);
    }

    @PostMapping("/vehiculos/{id}/retirar")
    public Map<String,Long> retire(@PathVariable long id) {
        var a = access.require("ADMIN","RESIDENTE");
        int count = db.update("""
            UPDATE vehiculo SET activo=NULL WHERE id=? AND edificio_id=? AND activo=1 AND
            (?='ADMIN' OR residente_id IN (SELECT r.id FROM residente r JOIN unidad u ON u.id=r.unidad_id
            WHERE r.edificio_id=? AND r.usuario_id=? AND r.activo AND u.activo))
            """,id,a.buildingId(),a.role(),a.buildingId(),a.userId());
        if (count==0) throw Access.denied();
        access.audit(a,"Baja","vehiculo",id,"");
        return Map.of("id",id);
    }

    @GetMapping("/ingresos")
    public List<Map<String,Object>> entries() {
        var a = access.require("ADMIN","CONSERJE","RESIDENTE");
        var rows = db.queryForList("""
            SELECT i.id,i.entrada_ms,i.salida_ms,i.limite_ms,i.aviso_ms,i.extension_min,i.extension_max,i.motivo,
                i.patente,s.codigo AS espacio,p.visitante,r.nombre AS responsable,CONCAT(t.nombre,' · ',u.numero) AS unidad,
                c.nombre AS recibio,d.nombre AS despidio
            FROM ingreso i JOIN permiso_visita p ON p.id=i.permiso_id AND p.edificio_id=i.edificio_id
            JOIN residente r ON r.id=p.residente_id AND r.edificio_id=p.edificio_id
            JOIN unidad u ON u.id=r.unidad_id AND u.edificio_id=r.edificio_id JOIN torre t ON t.id=u.torre_id
            JOIN usuario c ON c.id=i.recibio_id LEFT JOIN usuario d ON d.id=i.despidio_id
            LEFT JOIN espacio s ON s.id=i.espacio_id AND s.edificio_id=i.edificio_id
            WHERE i.edificio_id=? AND (?<>'RESIDENTE' OR (r.usuario_id=? AND r.activo AND u.activo))
            ORDER BY i.activo DESC,i.entrada_ms DESC
            """,a.buildingId(),a.role(),a.userId());
        long now = System.currentTimeMillis();
        for (var row : rows) {
            long start = ((Number)row.remove("entrada_ms")).longValue();
            var end = (Number)row.remove("salida_ms");
            long until = end==null ? now : end.longValue();
            row.put("fecha",date(start));
            row.put("estado",end==null ? "Dentro" : "Finalizado");
            row.put("salida",end==null ? null : date(until));
            row.put("tiempo",(until-start)/MINUTE+" min");
            var minutes = (Number)row.remove("extension_min");
            var cap = (Number)row.remove("extension_max");
            var reason = row.remove("motivo");
            if (row.get("limite_ms")!=null) {
                long limit = ((Number)row.get("limite_ms")).longValue();
                long warning = ((Number)row.get("aviso_ms")).longValue();
                long original = (limit-start)/MINUTE - (minutes==null ? 0 : minutes.longValue());
                row.put("regla",original+" min · Aviso previo "+(limit-warning)/MINUTE+" min · Extensión máxima "+cap+" min");
                row.put("extensible",end==null && cap.intValue()>0 && minutes==null && limit>now);
                if (minutes!=null) row.put("extension",minutes+" min · "+reason);
                if (until>=limit) row.put("exceso",Math.ceilDiv(until-limit,MINUTE)+" min");
            }
            status(row,now,end==null);
        }
        return rows;
    }

    @PostMapping("/ingresos/{id}/salir")
    public Map<String,Long> exit(@PathVariable long id) {
        var a = access.require("ADMIN","CONSERJE");
        var passes = db.queryForList("SELECT permiso_id FROM ingreso WHERE edificio_id=? AND id=?",
            Long.class,a.buildingId(),id);
        if (passes.isEmpty()) throw Access.denied();
        db.update("""
            UPDATE permiso_visita SET estado='Finalizada' WHERE id=? AND edificio_id=?
            AND estado='Autorizada' AND tipo<>'Frecuente'
            """,passes.getFirst(),a.buildingId());
        check(db.update("""
            UPDATE ingreso SET activo=NULL,salida_ms=?,despidio_id=? WHERE id=? AND edificio_id=? AND activo=1
            """,System.currentTimeMillis(),a.userId(),id,a.buildingId())==1,"La salida ya fue registrada.");
        access.audit(a,"Salida","ingreso",id,"");
        return Map.of("id",id);
    }

    @PostMapping("/ingresos/{id}/ampliar")
    public Map<String,Long> extend(@PathVariable long id,@Valid @RequestBody Extension f) {
        var a = access.require("ADMIN");
        long delta = f.minutos()*MINUTE;
        check(db.update("""
            UPDATE ingreso SET extension_min=?,motivo=?,limite_ms=limite_ms+?,aviso_ms=aviso_ms+?,aviso_enviado=false
            WHERE id=? AND edificio_id=? AND activo=1 AND extension_min IS NULL AND extension_max>=? AND limite_ms>?
            """,f.minutos(),f.motivo(),delta,delta,id,a.buildingId(),f.minutos(),System.currentTimeMillis())==1,
            "Revisa el máximo permitido. Solo puedes extender una vez antes del vencimiento.");
        access.audit(a,"Extensión","ingreso",id,f.minutos()+" min");
        return Map.of("id",id);
    }

    // El cambio de bandera y las notificaciones se confirman en la misma transacción.
    // Si otra instancia ya procesó la alerta, o cambió el plazo, no se envía nada.
    @Scheduled(fixedDelay=30000,initialDelay=30000)
    public void alerts() {
        long now = System.currentTimeMillis();
        var rows = db.queryForList("""
            SELECT i.id,i.edificio_id,i.limite_ms,i.patente,s.codigo,r.unidad_id,r.activo AS vigente
            FROM ingreso i JOIN edificio e ON e.id=i.edificio_id AND e.activo
            JOIN espacio s ON s.id=i.espacio_id AND s.edificio_id=i.edificio_id
            JOIN permiso_visita p ON p.id=i.permiso_id AND p.edificio_id=i.edificio_id
            JOIN residente r ON r.id=p.residente_id AND r.edificio_id=p.edificio_id
            WHERE i.activo=1 AND NOT i.vencido_enviado
            AND (i.limite_ms<=? OR (NOT i.aviso_enviado AND i.aviso_ms<=?))
            ORDER BY i.limite_ms LIMIT 200
            """,now,now);
        for (var row : rows) {
            long limit = ((Number)row.get("limite_ms")).longValue();
            long b = ((Number)row.get("edificio_id")).longValue();
            boolean expired = limit<=now;
            String flag = expired ? "vencido_enviado" : "aviso_enviado";
            if (db.update("UPDATE ingreso SET "+flag+"=true WHERE id=? AND edificio_id=? AND activo=1 "
                    +"AND limite_ms=? AND NOT vencido_enviado AND NOT "+flag,row.get("id"),b,limit)==0) continue;
            String title = expired ? "Estacionamiento vencido" : "Estacionamiento por vencer";
            String body = "Vehículo "+row.get("patente")+" en "+row.get("codigo")+". Límite "+date(limit).toLocalTime()+".";
            access.notifyRole(b,"CONSERJE",title,body);
            if (Boolean.TRUE.equals(row.get("vigente"))) {
                access.notifyUnit(b,((Number)row.get("unidad_id")).longValue(),title,
                    "La visita de tu unidad tiene un plazo de estacionamiento hasta las "+date(limit).toLocalTime()+".");
            }
        }
    }
}
