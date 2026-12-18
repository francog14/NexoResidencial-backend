package cl.nexoresidencial.core;

import java.sql.Statement;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component
public class Access {
    public static final ZoneId CHILE = ZoneId.of("America/Santiago");
    private final JdbcTemplate db;

    public Access(JdbcTemplate db) { this.db = db; }

    public LocalDateTime now() { return LocalDateTime.now(CHILE).withNano(0); }

    public static ResponseStatusException denied() {
        return new ResponseStatusException(HttpStatus.FORBIDDEN, "No tienes acceso a esta operación.");
    }

    public static void check(boolean allowed, String message) {
        if (!allowed) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }

    // A cada solicitud se revalidan edificio, usuario y membresía en la base.
    public Actor require(String... roles) {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !(auth.getPrincipal() instanceof Long user)
                || !(auth.getDetails() instanceof Long membership)) throw denied();
        List<Actor> actors = db.query("""
            SELECT u.nombre, m.rol, m.edificio_id FROM usuario u
            JOIN membresia m ON u.id=m.usuario_id LEFT JOIN edificio e ON e.id=m.edificio_id
            WHERE u.id=? AND m.id=? AND u.activo=true AND m.activo=true
            AND (e.activo=true OR m.rol='SUPER')
            """, (rs,i) -> new Actor(user, rs.getLong("edificio_id"), rs.getString("rol"),
                    rs.getString("nombre")), user, membership);
        if (actors.isEmpty()) throw denied();
        Actor actor = actors.getFirst();
        if (roles.length > 0 && !Arrays.asList(roles).contains(actor.role())) throw denied();
        return actor;
    }

    public void unit(Actor actor, long unidadId) {
        Integer count = db.queryForObject("""
            SELECT COUNT(*) FROM unidad u WHERE u.edificio_id=? AND u.id=? AND u.activo=true
            AND (? <> 'RESIDENTE' OR EXISTS(SELECT 1 FROM residente r WHERE r.edificio_id=u.edificio_id
            AND r.unidad_id=u.id AND r.usuario_id=? AND r.activo=true))
            """, Integer.class, actor.buildingId(), unidadId, actor.role(), actor.userId());
        if (count == null || count == 0) throw denied();
    }

    public long insert(String sql, Object... args) {
        var keys = new GeneratedKeyHolder();
        db.update(connection -> {
            var ps = connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS);
            for (int i=0; i<args.length; i++) ps.setObject(i+1, args[i]);
            return ps;
        }, keys);
        return ((Number) keys.getKeyList().getFirst().values().iterator().next()).longValue();
    }

    public void audit(Actor a, String accion, String entidad, long id, String detalle) {
        db.update("""
            INSERT INTO auditoria(edificio_id,usuario_id,accion,entidad,registro,detalle,fecha)
            VALUES (?,?,?,?,?,?,?)
            """, a.buildingId()==0 ? null : a.buildingId(),a.userId(),accion,entidad,id,
            detalle==null ? "" : detalle.substring(0,Math.min(detalle.length(),500)),now());
    }

    public void notify(long building, long user, String title, String body) {
        db.update("""
            INSERT INTO aviso(edificio_id,usuario_id,titulo,mensaje,fecha)
            SELECT ?,?,?,?,? WHERE EXISTS(SELECT 1 FROM membresia WHERE edificio_id=?
            AND usuario_id=? AND activo=true)
            """,building,user,title,body,now(),building,user);
    }

    public void notifyUnit(long building, long unit, String title, String body) {
        db.queryForList("""
            SELECT DISTINCT usuario_id FROM residente WHERE edificio_id=? AND unidad_id=?
            AND activo=true AND usuario_id IS NOT NULL
            """,Long.class,building,unit).forEach(user -> notify(building,user,title,body));
    }

    public void notifyRole(long building, String role, String title, String body) {
        db.queryForList("SELECT usuario_id FROM membresia WHERE edificio_id=? AND rol=? AND activo=true",
            Long.class,building,role).forEach(user -> notify(building,user,title,body));
    }
}
