package cl.nexoresidencial.comunidad;

import cl.nexoresidencial.core.Access;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;

@Service
class Directory {
    private final JdbcTemplate db;
    private final Access access;
    private final BCryptPasswordEncoder encoder;

    Directory(JdbcTemplate db,Access access,BCryptPasswordEncoder encoder) {
        this.db=db; this.access=access; this.encoder=encoder;
    }

    String encode(String password) {
        Access.check(password!=null && !password.isBlank() && password.length()>=10
            && password.getBytes(StandardCharsets.UTF_8).length<=72,
            "Para una cuenta nueva se necesita una contraseña de 10 a 72 bytes.");
        return encoder.encode(password);
    }

    long user(String nombre,String correo,String telefono,String clave) {
        String email=correo.strip().toLowerCase(Locale.ROOT);
        var ids=db.queryForList("SELECT id FROM usuario WHERE correo=? FOR UPDATE",Long.class,email);
        if(!ids.isEmpty()) return ids.getFirst(); // Una comunidad no puede cambiar las credenciales globales.
        return access.insert("INSERT INTO usuario(nombre,correo,telefono,clave) VALUES (?,?,?,?)",
            nombre.strip(),email,telefono,encode(clave));
    }

    long membership(long user,Long building,String role) {
        var existing=db.queryForList("SELECT id FROM membresia WHERE usuario_id=? AND edificio_id=? AND rol=?",
            Long.class,user,building,role);
        if(existing.isEmpty()) return access.insert(
            "INSERT INTO membresia(usuario_id,edificio_id,rol) VALUES (?,?,?)",user,building,role);
        db.update("UPDATE membresia SET activo=true WHERE id=?",existing.getFirst());
        return existing.getFirst();
    }

    void changePassword(long id,String current,String password) {
        var passwordHash=db.queryForObject("SELECT clave FROM usuario WHERE id=? FOR UPDATE",String.class,id);
        Access.check(current.getBytes(StandardCharsets.UTF_8).length<=72 && encoder.matches(current,passwordHash),
            "La contraseña actual es incorrecta.");
        db.update("UPDATE usuario SET clave=?,version_sesion=version_sesion+1 WHERE id=?",encode(password),id);
        db.update("DELETE FROM recuperacion WHERE usuario_id=?",id);
    }
}
