package cl.nexoresidencial.auth;

import jakarta.persistence.*;

@Entity
@Table(name="usuario")
class Account {
    @Id Long id;
    String nombre;
    String correo;
    String clave;
    boolean activo;
    @Column(name="version_sesion") long version;
}
