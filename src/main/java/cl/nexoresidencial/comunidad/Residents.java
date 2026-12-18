package cl.nexoresidencial.comunidad;

import cl.nexoresidencial.core.Access;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.LocalDate;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@Transactional
@RequestMapping("/api/v1")
class Residents {
    private final JdbcTemplate db;
    private final Access access;
    private final Directory directory;

    Residents(JdbcTemplate db, Access access, Directory directory) {
        this.db=db; this.access=access; this.directory=directory;
    }

    record Resident(@Positive long unidadId,@NotBlank @Size(max=120) String nombre,
        @Email @Size(max=180) String correo,@Size(max=30) String telefono,
        @NotNull @Pattern(regexp="Propietario|Arrendatario|Integrante") String relacion,
        LocalDate ingreso,boolean autoriza,boolean cuenta,@Size(max=72) String clave) {}
    record Permission(@NotNull Boolean autoriza,@Size(max=30) String telefono) {}
    record Staff(@NotBlank @Size(max=120) String nombre,@Email @NotBlank @Size(max=180) String correo,
        @Size(max=30) String telefono,@Size(max=72) String clave,
        @NotNull @Pattern(regexp="ADMIN|CONSERJE") String rol) {}
    record Contact(@Size(max=30) String telefono) {}
    record Password(@NotBlank @Size(max=72) String actual,@NotBlank @Size(min=10,max=72) String nueva) {}

    @GetMapping("/residentes") List<Map<String,Object>> residents() {
        var a=access.require("ADMIN","CONSERJE","RESIDENTE");
        return db.queryForList("""
            SELECT r.id,r.nombre,r.correo,r.telefono,r.relacion,r.ingreso,r.termino,r.activo,
            r.autoriza,r.unidad_id AS unidadId,CONCAT(t.nombre,' · ',u.numero) AS unidad,
            CONCAT(r.nombre,' · ',t.nombre,' · ',u.numero) AS label,
            CASE WHEN r.usuario_id IS NULL THEN 'Sin cuenta' ELSE 'Con cuenta' END AS acceso
            FROM residente r JOIN unidad u ON u.id=r.unidad_id JOIN torre t ON t.id=u.torre_id
            WHERE r.edificio_id=? AND (?='ADMIN' OR r.activo=true)
            AND (?<>'RESIDENTE' OR r.usuario_id=?) ORDER BY r.activo DESC,r.nombre
            """,a.buildingId(),a.role(),a.role(),a.userId());
    }

    @PostMapping("/residentes") Map<String,Long> add(@Valid @RequestBody Resident f) {
        var a=access.require("ADMIN");
        long b=a.buildingId();
        if(db.queryForList("SELECT id FROM unidad WHERE id=? AND edificio_id=? AND activo=true FOR UPDATE",
            f.unidadId(),b).isEmpty()) throw Access.denied();
        var start=f.ingreso()==null?access.now().toLocalDate():f.ingreso();
        Access.check(!start.isAfter(access.now().toLocalDate()),"El ingreso no puede estar en el futuro.");
        Long user=null;
        if(f.cuenta()) {
            Access.check(f.correo()!=null && !f.correo().isBlank(),"Ingresa el correo de la cuenta.");
            user=directory.user(f.nombre(),f.correo(),f.telefono(),f.clave());
            Access.check(db.queryForList("""
                SELECT id FROM residente WHERE usuario_id=? AND unidad_id=? AND edificio_id=? AND activo=true
                """,user,f.unidadId(),b).isEmpty(),"Ya existe una residencia activa para esta cuenta y unidad.");
            directory.membership(user,b,"RESIDENTE");
        }
        long id=access.insert("""
            INSERT INTO residente(edificio_id,usuario_id,unidad_id,nombre,correo,telefono,relacion,ingreso,autoriza)
            VALUES (?,?,?,?,?,?,?,?,?)
            """,b,user,f.unidadId(),f.nombre().strip(),f.correo(),f.telefono(),f.relacion(),start,f.autoriza());
        access.audit(a,"Alta","residente",id,"Unidad "+f.unidadId()+", autoriza="+f.autoriza());
        return Map.of("id",id);
    }

    @PostMapping("/residentes/{id}/editar") Map<String,Long> edit(@PathVariable long id,@Valid @RequestBody Permission f) {
        var a=access.require("ADMIN");
        if(db.update("UPDATE residente SET autoriza=?,telefono=? WHERE id=? AND edificio_id=? AND activo=true",
                f.autoriza(),f.telefono(),id,a.buildingId())==0) throw Access.denied();
        access.audit(a,"Permisos","residente",id,"Autoriza="+f.autoriza());
        return Map.of("id",id);
    }

    @PostMapping("/residentes/{id}/terminar") Map<String,Long> end(@PathVariable long id) {
        var a=access.require("ADMIN");
        long b=a.buildingId();
        var ids=db.queryForList("SELECT usuario_id FROM residente WHERE id=? AND edificio_id=? AND activo=true FOR UPDATE",
            Long.class,id,b);
        if(ids.isEmpty()) throw Access.denied();
        db.update("UPDATE residente SET activo=false,autoriza=false,termino=? WHERE id=? AND edificio_id=?",
            access.now().toLocalDate(),id,b);
        db.update("UPDATE vehiculo SET activo=NULL WHERE edificio_id=? AND residente_id=? AND activo=1",b,id);
        Long user=ids.getFirst();
        if(user!=null) {
            db.update("""
                UPDATE membresia SET activo=false WHERE usuario_id=? AND edificio_id=? AND rol='RESIDENTE'
                AND NOT EXISTS(SELECT 1 FROM residente WHERE edificio_id=? AND usuario_id=? AND activo=true)
                """,user,b,b,user);
        }
        access.audit(a,"Fin de residencia","residente",id,"");
        return Map.of("id",id);
    }

    @GetMapping("/personal") List<Map<String,Object>> staff() {
        var a=access.require("ADMIN");
        return db.queryForList("""
            SELECT m.id,u.nombre,u.correo,u.telefono,m.rol,m.activo FROM membresia m
            JOIN usuario u ON u.id=m.usuario_id WHERE m.edificio_id=? AND m.rol IN ('ADMIN','CONSERJE')
            ORDER BY m.activo DESC,u.nombre
            """,a.buildingId());
    }

    @PostMapping("/personal") Map<String,Long> staff(@Valid @RequestBody Staff f) {
        var a=access.require("ADMIN");
        long user=directory.user(f.nombre(),f.correo(),f.telefono(),f.clave());
        long id=directory.membership(user,a.buildingId(),f.rol());
        access.audit(a,"Alta de personal","membresia",id,f.rol());
        return Map.of("id",id);
    }

    @PostMapping("/personal/{id}/estado") Map<String,Long> staffStatus(@PathVariable long id,@Valid @RequestBody Buildings.Status f) {
        var a=access.require("ADMIN");
        if(db.update("""
            UPDATE membresia SET activo=? WHERE id=? AND edificio_id=? AND usuario_id<>? AND rol IN ('ADMIN','CONSERJE')
            """,f.activo(),id,a.buildingId(),a.userId())==0) throw Access.denied();
        access.audit(a,"Acceso de personal","membresia",id,"Activo="+f.activo());
        return Map.of("id",id);
    }

    @GetMapping("/perfil") List<Map<String,Object>> profile() {
        return db.queryForList("SELECT id,nombre,correo,telefono FROM usuario WHERE id=?",access.require().userId());
    }

    @PostMapping("/perfil/{id}/telefono") Map<String,Long> phone(@PathVariable long id,@Valid @RequestBody Contact f) {
        var a=access.require();
        if(id!=a.userId()) throw Access.denied();
        db.update("UPDATE usuario SET telefono=? WHERE id=?",f.telefono(),id);
        db.update("UPDATE residente SET telefono=? WHERE usuario_id=? AND edificio_id=? AND activo=true",
            f.telefono(),id,a.buildingId());
        access.audit(a,"Actualización de contacto","usuario",id,"");
        return Map.of("id",id);
    }

    @PostMapping("/perfil/{id}/clave") Map<String,Long> password(@PathVariable long id,@Valid @RequestBody Password f) {
        var a=access.require();
        if(id!=a.userId()) throw Access.denied();
        directory.changePassword(id,f.actual(),f.nueva());
        access.audit(a,"Cambio de contraseña","usuario",id,"");
        return Map.of("id",id);
    }

    @GetMapping("/avisos") List<Map<String,Object>> notices() {
        var a=access.require("ADMIN","CONSERJE","RESIDENTE");
        return db.queryForList("""
            SELECT id,titulo,mensaje,fecha,leido,envio FROM aviso WHERE edificio_id=? AND usuario_id=?
            ORDER BY leido,fecha DESC LIMIT 200
            """,a.buildingId(),a.userId());
    }

    @PostMapping("/avisos/{id}/leer") Map<String,Long> read(@PathVariable long id) {
        var a=access.require();
        if(db.update("UPDATE aviso SET leido=true WHERE id=? AND edificio_id=? AND usuario_id=?",
            id,a.buildingId(),a.userId())==0) throw Access.denied();
        return Map.of("id",id);
    }

    @GetMapping("/auditoria") List<Map<String,Object>> audit() {
        var a=access.require("ADMIN");
        return db.queryForList("""
            SELECT a.id,a.accion,a.entidad,a.registro,a.fecha,a.detalle,u.nombre AS responsable
            FROM auditoria a JOIN usuario u ON u.id=a.usuario_id
            WHERE a.edificio_id=? ORDER BY a.id DESC LIMIT 1000
            """,a.buildingId());
    }
}
