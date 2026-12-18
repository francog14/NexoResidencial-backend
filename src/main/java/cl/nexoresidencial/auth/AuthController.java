package cl.nexoresidencial.auth;

import cl.nexoresidencial.core.Access;
import cl.nexoresidencial.core.Actor;
import cl.nexoresidencial.core.Mailer;
import jakarta.servlet.http.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/auth")
class AuthController {
    private final Accounts accounts;
    private final BCryptPasswordEncoder encoder;
    private final JdbcTemplate db;
    private final HttpSessionSecurityContextRepository sessions;
    private final Mailer mail;
    private final Access access;
    private final String dummy;
    @Value("${nexo.base-url}") private String baseUrl;

    AuthController(Accounts accounts, BCryptPasswordEncoder encoder, JdbcTemplate db,
            HttpSessionSecurityContextRepository sessions, Mailer mail, Access access) {
        this.accounts=accounts; this.encoder=encoder; this.db=db;
        this.sessions=sessions; this.mail=mail; this.access=access;
        this.dummy=encoder.encode(UUID.randomUUID().toString());
    }

    record Login(@Email @NotBlank @Size(max=180) String correo,@NotBlank @Size(max=72) String password) {}
    record Select(@Positive long membershipId) {}
    record Recover(@Email @NotBlank @Size(max=180) String correo) {}
    record Reset(@NotBlank @Size(max=100) String token,@NotBlank @Size(min=10,max=72) String password) {}
    record Membership(long id,long buildingId,String building,String role) {}
    record Identity(long id,String nombre,String correo,String role,long buildingId,String building,
                    long membershipId,List<Membership> memberships) {}

    private List<Membership> memberships(long id) {
        return db.query("""
            SELECT m.id, m.edificio_id, COALESCE(e.nombre,'NexoResidencial'), m.rol FROM membresia m
            LEFT JOIN edificio e ON e.id=m.edificio_id
            WHERE m.usuario_id=? AND m.activo=true AND (m.rol='SUPER' OR e.activo=true)
            ORDER BY m.id
            """,(r,i)->new Membership(r.getLong(1),r.getLong(2),r.getString(3),r.getString(4)),id);
    }

    private Identity identity(Account u,List<Membership> list,long selected) {
        var current = list.stream().filter(m->m.id()==selected).findFirst().orElse(null);
        if (selected!=0 && current==null) throw Access.denied();
        return new Identity(u.id,u.nombre,u.correo,current==null?null:current.role(),
            current==null?0:current.buildingId(), current==null?"":current.building(),selected,list);
    }

    private Identity signIn(Account u,List<Membership> list,long selected,HttpServletRequest request,HttpServletResponse response) {
        Identity who = identity(u,list,selected);
        var old = request.getSession(false);
        if (old != null) old.invalidate();
        request.getSession(true).setAttribute("version",u.version);
        var auth = new UsernamePasswordAuthenticationToken(u.id,null, List.of(new SimpleGrantedAuthority(
            who.role()==null ? "PENDING" : "ROLE_"+who.role())));
        auth.setDetails(selected);
        var ctx = SecurityContextHolder.createEmptyContext();
        ctx.setAuthentication(auth);
        SecurityContextHolder.setContext(ctx);
        sessions.saveContext(ctx,request,response);
        if (selected!=0) access.audit(access.require(),"Inicio de sesión","membresia",selected,"");
        return who;
    }

    @GetMapping("/csrf") Map<String,String> csrf(CsrfToken token) { return Map.of("token",token.getToken()); }

    @PostMapping("/login") Identity login(@Valid @RequestBody Login form,HttpServletRequest req,HttpServletResponse res) {
        String email = form.correo().strip().toLowerCase(Locale.ROOT);
        long attempt = attempt(req,email,"login");
        var user = accounts.findByCorreo(email).orElse(null);
        boolean valid = form.password().getBytes(StandardCharsets.UTF_8).length<=72
            && encoder.matches(form.password(),user==null ? dummy : user.clave);
        var list = user==null || !valid || !user.activo ? List.<Membership>of() : memberships(user.id);
        if (list.isEmpty()) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,"Correo o contraseña incorrectos.");
        db.update("UPDATE intento SET exito=true WHERE id=?",attempt);
        return signIn(user,list,list.size()==1 ? list.getFirst().id() : 0,req,res);
    }

    @GetMapping("/me") Identity me(Authentication auth) {
        var u = accounts.findById((Long)auth.getPrincipal()).orElseThrow(Access::denied);
        var list = memberships(u.id);
        long selected = (Long)auth.getDetails();
        return identity(u,list,list.stream().anyMatch(m->m.id()==selected)?selected:0);
    }

    @PostMapping("/contexto") Identity context(@Valid @RequestBody Select form, Authentication auth,
            HttpServletRequest req,HttpServletResponse res) {
        var user = accounts.findById((Long)auth.getPrincipal()).orElseThrow(Access::denied);
        return signIn(user,memberships(user.id),form.membershipId(),req,res);
    }

    @PostMapping("/logout") Map<String,Boolean> logout(HttpServletRequest req) {
        var old=req.getSession(false);
        if(old!=null) old.invalidate();
        SecurityContextHolder.clearContext();
        return Map.of("ok",true);
    }

    private static String hash(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch(NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    private long attempt(HttpServletRequest req, String email, String operation) {
        long time=System.currentTimeMillis();
        String ip=hash(req.getRemoteAddr()), user=hash(email);
        Integer recent=db.queryForObject("""
            SELECT COUNT(*) FROM intento WHERE instante>? AND operacion=? AND exito=false
            AND (cuenta=? OR origen=?)
            """,Integer.class,time-600000,operation,user,ip);
        if (recent!=null && recent>=10) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,
                "Demasiados intentos. Espera diez minutos.");
        return access.insert("INSERT INTO intento(origen,cuenta,operacion,exito,instante) VALUES (?,?,?,false,?)",
            ip,user,operation,time);
    }

    @PostMapping("/recuperar") Map<String,String> recover(@Valid @RequestBody Recover form,HttpServletRequest req) {
        if (!mail.enabled()) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
            "La recuperación por correo aún no está configurada. Contacta a administración.");
        String email=form.correo().strip().toLowerCase(Locale.ROOT);
        attempt(req,email,"recuperar");
        accounts.findByCorreo(email).filter(u->u.activo).ifPresent(u-> {
            byte[] bytes=new byte[32];
            new SecureRandom().nextBytes(bytes);
            String token=HexFormat.of().formatHex(bytes);
            db.update("DELETE FROM recuperacion WHERE usuario_id=? OR expira<?",u.id,System.currentTimeMillis());
            db.update("INSERT INTO recuperacion(token_hash,usuario_id,expira) VALUES(?,?,?)",
                hash(token),u.id,System.currentTimeMillis()+900000);
            mail.recovery(email,baseUrl+"/?token="+token);
        });
        return Map.of("message","Si tu cuenta está habilitada, recibirás un enlace válido por 15 minutos.");
    }

    @Transactional
    @PostMapping("/restablecer") Map<String,Boolean> reset(@Valid @RequestBody Reset form) {
        Access.check(form.password().getBytes(StandardCharsets.UTF_8).length<=72,"Contraseña demasiado larga.");
        var ids=db.queryForList("SELECT usuario_id FROM recuperacion WHERE token_hash=? AND expira>? FOR UPDATE",
            Long.class,hash(form.token()),System.currentTimeMillis());
        Access.check(!ids.isEmpty(),"El enlace venció o ya fue utilizado.");
        long id=ids.getFirst();
        db.update("UPDATE usuario SET clave=?,version_sesion=version_sesion+1 WHERE id=?",encoder.encode(form.password()),id);
        db.update("DELETE FROM recuperacion WHERE usuario_id=?",id);
        return Map.of("ok",true);
    }
}
