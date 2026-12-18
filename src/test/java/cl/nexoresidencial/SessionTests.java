package cl.nexoresidencial;

import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.regex.Pattern;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
class SessionTests {
    @LocalServerPort int port;
    @Autowired JdbcTemplate db;
    private final HttpClient client=HttpClient.newBuilder()
        .cookieHandler(new CookieManager(null,CookiePolicy.ACCEPT_ALL)).build();
    private String token;

    private String api(String route, String payload, int expected) throws Exception {
        var req=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/v1/"+route));
        if (payload!=null) {
            req.header("Content-Type","application/json").POST(HttpRequest.BodyPublishers.ofString(payload));
            if(token!=null) req.header("X-CSRF-TOKEN",token);
        }
        var res=client.send(req.build(),HttpResponse.BodyHandlers.ofString());
        assertEquals(expected,res.statusCode(),route+" "+res.body());
        return res.body();
    }
    private void csrf() throws Exception {
        var match=Pattern.compile("\"token\":\"([^\"]+)\"").matcher(api("auth/csrf",null,200));
        assertTrue(match.find()); token=match.group(1);
    }
    private String login(String name) throws Exception {
        csrf();
        String result=api("auth/login","{\"correo\":\""+name+"@nexo.test\",\"password\":\"PruebasNexo!42\"}",200);
        csrf();
        return result;
    }
    @Test void sessionAndPermissions() throws Exception {
        api("auth/me",null,401);
        api("auth/login","{}",403);
        csrf();
        api("auth/login","{\"correo\":\"admin@nexo.test\",\"password\":\"mala\"}",401);
        String me=login("residente");
        assertTrue(me.contains("RESIDENTE"));
        assertFalse(me.contains("clave"));
        assertTrue(api("unidades",null,200).contains("101"));
        assertFalse(api("unidades",null,200).contains("102"));
        api("personal",null,403);
        api("edificios",null,403);
        api("auth/contexto","{\"membershipId\":2}",403);
        api("torres","{\"nombre\":\"Otra\"}",403);
        api("auth/logout","{}",200);
        api("auth/me",null,401);
    }

    @Test void twoBuildingsCannotAccessEachOther() throws Exception {
        login("super");
        api("residentes",null,403);
        api("edificios","""
            {"nombre":"Alameda Test","direccion":"Sur 12","plan":"Piloto","administrador":"Alicia",
             "correo":"alicia@nexo.test","clave":"PruebasNexo!42"}
            """,200);
        login("alicia");
        assertEquals("[]",api("residentes",null,200));
        assertEquals("[]",api("unidades",null,200));
        assertEquals("[]",api("encomiendas",null,200));
        assertEquals("[]",api("solicitudes",null,200));
        assertEquals("[]",api("espacios",null,200));
        api("torres/1/editar","{\"nombre\":\"Sin acceso\"}",403);
        api("unidades/1/estado","{\"activo\":false}",403);
        api("residentes/1/terminar","{}",403);
        api("avisos/1/leer","{}",403);
        api("torres","{\"nombre\":\"Torre Oculta\"}",200);
        login("admin");
        assertFalse(api("torres",null,200).contains("Oculta"));
        assertTrue(api("ajustes",null,200).contains("420"));
        api("ajustes/1/editar","""
            {"nombre":"Una","direccion":"A","limiteMin":30,"avisoMin":30,"telefonoVisita":false,"extensionMin":0}
            """,400);
        api("unidades/1/estado","{\"activo\":false}",400);
    }

    @Test void immediateRevocationAndTokenReuse() throws Exception {
        login("admin");
        api("personal","""
            {"nombre":"Conserje temporal","correo":"temporal@nexo.test","clave":"PruebasNexo!42","rol":"CONSERJE"}
            """,200);
        login("temporal");
        api("unidades",null,200);
        Long id=db.queryForObject("SELECT id FROM usuario WHERE correo='temporal@nexo.test'",Long.class);
        db.update("UPDATE membresia SET activo=false WHERE usuario_id=?",id);
        api("unidades",null,403);
        String hash=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest("un-uso".getBytes(StandardCharsets.UTF_8)));
        db.update("INSERT INTO recuperacion(token_hash,usuario_id,expira) VALUES (?,?,?)",hash,id,System.currentTimeMillis()+60000);
        String reset="{\"token\":\"un-uso\",\"password\":\"cambio_temporal_123\"}";
        api("auth/restablecer",reset,200);
        api("auth/me",null,401);
        csrf();
        api("auth/restablecer",reset,400);
    }

    @Test void choosingMembershipRotatesSessionAndRole() throws Exception {
        login("admin");
        api("personal","""
            {"nombre":"Daniela","correo":"doble@nexo.test","clave":"PruebasNexo!42","rol":"CONSERJE"}
            """,200);
        api("residentes","""
            {"nombre":"Daniela","correo":"doble@nexo.test","unidadId":2,"relacion":"Integrante","cuenta":true,"autoriza":false}
            """,200);
        String who=login("doble");
        assertTrue(who.contains("\"membershipId\":0"));
        api("unidades",null,403);
        var roles=db.queryForList("""
            SELECT m.id FROM membresia m JOIN usuario u ON u.id=m.usuario_id WHERE u.correo='doble@nexo.test'
            ORDER BY m.rol
            """,Long.class);
        assertEquals(2,roles.size());
        api("auth/contexto","{\"membershipId\":"+roles.get(0)+"}",200);
        api("espacios",null,200);
        api("auth/contexto","{\"membershipId\":"+roles.get(1)+"}",403);
        csrf();
        api("auth/contexto","{\"membershipId\":"+roles.get(1)+"}",200);
        api("espacios",null,403);
        assertTrue(api("unidades",null,200).contains("102"));
        assertFalse(api("unidades",null,200).contains("101"));
    }
}
