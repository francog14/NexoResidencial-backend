package cl.nexoresidencial.comunidad;

import cl.nexoresidencial.core.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
@Transactional
class Buildings {
    private final Access access;
    private final JdbcTemplate db;
    private final Directory directory;

    Buildings(Access access,JdbcTemplate db,Directory directory) {
        this.access=access; this.db=db; this.directory=directory;
    }

    record NewBuilding(@NotBlank @Size(max=120) String nombre,@NotBlank @Size(max=200) String direccion,
        @NotBlank @Size(max=60) String plan,@NotBlank @Size(max=120) String administrador,
        @Email @NotBlank @Size(max=180) String correo,@Size(max=72) String clave) {}
    record License(@NotBlank @Size(max=60) String plan,@NotNull Boolean activo) {}
    record Rules(@NotBlank @Size(max=120) String nombre,@NotBlank @Size(max=200) String direccion,
        @Size(max=160) String contacto,@Min(1) @Max(10080) int limiteMin,@Min(0) int avisoMin,
        @Min(0) @Max(1440) int extensionMin,boolean telefonoVisita) {}
    record Tower(@NotBlank @Size(max=80) String nombre) {}
    record Unit(@Positive long torreId,@NotBlank @Size(max=30) String numero,@Size(max=20) String piso,
        @Size(max=40) String bodega,@Size(max=40) String estacionamiento) {}
    record Status(@NotNull Boolean activo) {}

    @GetMapping("/salud") Map<String,String> health() {
        db.queryForObject("SELECT 1",Integer.class);
        return Map.of("estado","ok");
    }

    @GetMapping("/edificios") List<Map<String,Object>> buildings() {
        access.require("SUPER");
        return db.queryForList("""
            SELECT e.id,e.nombre,e.direccion,e.plan,e.activo,
            (SELECT COUNT(*) FROM unidad u WHERE u.edificio_id=e.id AND u.activo=true) AS unidades
            FROM edificio e ORDER BY e.nombre
            """);
    }

    @PostMapping("/edificios") Map<String,Long> create(@Valid @RequestBody NewBuilding f) {
        var a=access.require("SUPER");
        long id=access.insert("INSERT INTO edificio(nombre,direccion,plan) VALUES (?,?,?)",
            f.nombre().strip(),f.direccion(),f.plan());
        long user=directory.user(f.administrador(),f.correo(),null,f.clave());
        directory.membership(user,id,"ADMIN");
        access.audit(a,"Alta","edificio",id,"Plan "+f.plan());
        return Map.of("id",id);
    }

    @PostMapping("/edificios/{id}/licencia") Map<String,Long> license(@PathVariable long id,@Valid @RequestBody License f) {
        var a=access.require("SUPER");
        if(db.update("UPDATE edificio SET plan=?, activo=? WHERE id=?",f.plan(),f.activo(),id)==0) throw Access.denied();
        access.audit(a,"Licencia","edificio",id,f.plan()+" · activo="+f.activo());
        return Map.of("id",id);
    }

    @GetMapping("/ajustes") List<Map<String,Object>> rules() {
        var a=access.require("ADMIN");
        return db.queryForList("""
            SELECT id,nombre,direccion,contacto,limite_min AS limiteMin,aviso_min AS avisoMin,
            extension_min AS extensionMin,telefono_visita AS telefonoVisita FROM edificio WHERE id=?
            """,a.buildingId());
    }

    @PostMapping("/ajustes/{id}/editar") Map<String,Long> rules(@PathVariable long id,@Valid @RequestBody Rules f) {
        var a=access.require("ADMIN");
        if(id!=a.buildingId()) throw Access.denied();
        Access.check(f.avisoMin()<f.limiteMin(),"La advertencia debe ser menor al límite.");
        var before=db.queryForMap("SELECT limite_min,aviso_min,extension_min,telefono_visita FROM edificio WHERE id=? FOR UPDATE",id);
        db.update("""
            UPDATE edificio SET nombre=?,direccion=?,contacto=?,limite_min=?,aviso_min=?,extension_min=?,telefono_visita=?
            WHERE id=?
            """,f.nombre(),f.direccion(),f.contacto(),f.limiteMin(),f.avisoMin(),f.extensionMin(),f.telefonoVisita(),id);
        access.audit(a,"Configuración","edificio",id,before+" → límite="+f.limiteMin()+", aviso="+f.avisoMin()
            +", extensión="+f.extensionMin()+", autorización telefónica="+f.telefonoVisita());
        return Map.of("id",id);
    }

    @GetMapping("/torres") List<Map<String,Object>> towers() {
        var a=access.require("ADMIN","CONSERJE","RESIDENTE");
        return db.queryForList("""
            SELECT t.id,t.nombre,t.nombre AS label FROM torre t WHERE t.edificio_id=?
            AND (? <> 'RESIDENTE' OR EXISTS(SELECT 1 FROM unidad u JOIN residente r ON r.unidad_id=u.id
              WHERE u.torre_id=t.id AND r.usuario_id=? AND r.activo=true AND u.activo=true
              AND r.edificio_id=t.edificio_id)) ORDER BY t.nombre
            """,a.buildingId(),a.role(),a.userId());
    }

    @PostMapping("/torres") Map<String,Long> addTower(@Valid @RequestBody Tower f) {
        var a=access.require("ADMIN");
        long id=access.insert("INSERT INTO torre(edificio_id,nombre) VALUES(?,?)",a.buildingId(),f.nombre().strip());
        access.audit(a,"Creación","torre",id,"");
        return Map.of("id",id);
    }

    @PostMapping("/torres/{id}/editar") Map<String,Long> rename(@PathVariable long id,@Valid @RequestBody Tower f) {
        var a=access.require("ADMIN");
        if(db.update("UPDATE torre SET nombre=? WHERE id=? AND edificio_id=?",f.nombre().strip(),id,a.buildingId())==0)
            throw Access.denied();
        access.audit(a,"Edición","torre",id,"");
        return Map.of("id",id);
    }

    @GetMapping("/unidades") List<Map<String,Object>> units() {
        var a=access.require("ADMIN","CONSERJE","RESIDENTE");
        return db.queryForList("""
            SELECT u.id, CONCAT(t.nombre,' · ',u.numero) AS label,u.torre_id AS torreId,t.nombre AS torre,
            u.numero,u.piso,u.bodega,u.estacionamiento,u.activo FROM unidad u JOIN torre t ON u.torre_id=t.id
            WHERE u.edificio_id=? AND (? <> 'RESIDENTE' OR (u.activo=true AND EXISTS(SELECT 1 FROM residente r
            WHERE r.unidad_id=u.id AND r.edificio_id=u.edificio_id AND r.usuario_id=? AND r.activo=true)))
            ORDER BY t.nombre,u.numero
            """,a.buildingId(),a.role(),a.userId());
    }

    @PostMapping("/unidades") Map<String,Long> addUnit(@Valid @RequestBody Unit f) {
        var a=access.require("ADMIN");
        if(db.queryForList("SELECT id FROM torre WHERE id=? AND edificio_id=?",f.torreId(),a.buildingId()).isEmpty())
            throw Access.denied();
        long id=access.insert("""
            INSERT INTO unidad(edificio_id,torre_id,numero,piso,bodega,estacionamiento) VALUES (?,?,?,?,?,?)
            """,a.buildingId(),f.torreId(),f.numero().strip(),f.piso(),f.bodega(),f.estacionamiento());
        access.audit(a,"Creación","unidad",id,"");
        return Map.of("id",id);
    }

    @PostMapping("/unidades/{id}/estado") Map<String,Long> state(@PathVariable long id,@Valid @RequestBody Status f) {
        var a=access.require("ADMIN");
        long building=a.buildingId();
        if(db.queryForList("SELECT id FROM unidad WHERE id=? AND edificio_id=? FOR UPDATE",id,building).isEmpty())
            throw Access.denied();
        if(!f.activo()) Access.check(db.queryForList(
            "SELECT id FROM residente WHERE edificio_id=? AND unidad_id=? AND activo=true",building,id).isEmpty(),
            "Antes de desactivar esta unidad, finaliza sus residencias activas.");
        db.update("UPDATE unidad SET activo=? WHERE id=? AND edificio_id=?",f.activo(),id,building);
        access.audit(a,"Estado","unidad",id,"Activa="+f.activo());
        return Map.of("id",id);
    }
}
