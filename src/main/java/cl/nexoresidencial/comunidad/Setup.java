package cl.nexoresidencial.comunidad;

import cl.nexoresidencial.core.Access;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
class Setup implements ApplicationRunner {
    private final Environment env;
    private final JdbcTemplate db;
    private final Directory directory;
    private final Access access;

    @Value("${nexo.bootstrap.email:}") String email;
    @Value("${nexo.bootstrap.password:}") String password;
    @Value("${nexo.demo.password:}") String demoPassword;

    Setup(Environment env, JdbcTemplate db, Directory directory, Access access) {
        this.env=env; this.db=db; this.directory=directory; this.access=access;
    }

    @Override @Transactional
    public void run(ApplicationArguments args) {
        if (db.queryForObject("SELECT COUNT(*) FROM usuario",Long.class)>0) return;
        if (!env.matchesProfiles("demo")) {
            if (email.isBlank() || password.isBlank()) throw new IllegalStateException(
                "Configura NEXO_ADMIN_EMAIL y NEXO_ADMIN_PASSWORD para inicializar la primera cuenta.");
            long id=directory.user("Administración Nexo",email,null,password);
            directory.membership(id,null,"SUPER");
            return;
        }
        var now=access.now();
        long building=access.insert("INSERT INTO edificio(nombre,direccion,telefono_visita,extension_min) VALUES(?,?,true,60)",
            "Parque Andino","Av. del Parque 1250, Ñuñoa");
        String[] roles={"SUPER","ADMIN","CONSERJE","RESIDENTE"};
        String[] names={"Soporte Nexo","Valentina Rojas","Gabriel Torres","Camila Díaz"};
        for(int i=0;i<roles.length;i++) {
            long id=directory.user(names[i],roles[i].toLowerCase(java.util.Locale.ROOT)+"@nexo.test",null,demoPassword);
            directory.membership(id,i==0 ? null : building,roles[i]);
        }
        db.update("INSERT INTO torre(edificio_id,nombre) VALUES(1,'Torre A'),(1,'Torre B')");
        db.update("""
            INSERT INTO unidad(edificio_id,torre_id,numero,piso) VALUES
            (1,1,'101','1'),(1,1,'102','1'),(1,1,'201','2'),(1,2,'301','3'),(1,2,'302','3')
            """);
        db.update("""
            INSERT INTO residente(edificio_id,unidad_id,usuario_id,nombre,correo,relacion,ingreso,autoriza)
            VALUES(1,1,4,'Camila Díaz','residente@nexo.test','Propietario',?,true)
            """,now.toLocalDate().minusMonths(2));
        db.update("INSERT INTO espacio(edificio_id,codigo) VALUES (1,'V-01'),(1,'V-02'),(1,'V-03'),(1,'V-04')");
        db.update("""
            INSERT INTO encomienda(edificio_id,residente_id,unidad_id,empresa,observaciones,fecha,recibido_por)
            VALUES (1,1,1,'Chilexpress','Caja pequeña',?,3)
            """,now.minusMinutes(45));
        db.update("""
            INSERT INTO caso(edificio_id,unidad_id,autor_id,tipo,categoria,prioridad,titulo,descripcion,estado,fecha,creado_en,actualizado_en)
            VALUES(1,1,4,'Solicitud','Mantención','Normal','Luz del pasillo','La lámpara parpadea junto al ascensor.','Pendiente',?,?,?)
            """,now.minusHours(3),now.minusHours(3),now.minusHours(3));
        db.update("""
            INSERT INTO comunicado(edificio_id,autor_id,destino,titulo,mensaje,importante,creado_en,fecha,aviso_en)
            VALUES(1,2,'Todo el edificio','Mantención de ascensores','Usa el ascensor sur durante la mantención del lunes, de 9 a 11 h.',true,?,?,?)
            """,now.minusHours(2),now.minusHours(2),now.minusHours(2));
        access.notify(1,4,"Encomienda en conserjería","Puedes retirar tu encomienda de Chilexpress.");
        access.notify(1,2,"Nueva solicitud","Luz del pasillo · Torre A · 101");
    }
}
