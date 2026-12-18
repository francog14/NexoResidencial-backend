CREATE TABLE edificio (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    nombre VARCHAR(120) NOT NULL, direccion VARCHAR(200) NOT NULL,
    contacto VARCHAR(160), plan VARCHAR(60) NOT NULL DEFAULT 'Piloto',
    activo BOOLEAN NOT NULL DEFAULT TRUE,
    limite_min INT NOT NULL DEFAULT 420, aviso_min INT NOT NULL DEFAULT 30,
    telefono_visita BOOLEAN NOT NULL DEFAULT FALSE, extension_min INT NOT NULL DEFAULT 0,
    creado TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    CHECK (limite_min > 0 AND aviso_min >= 0 AND aviso_min < limite_min AND extension_min >= 0)
);
CREATE TABLE usuario (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    nombre VARCHAR(120) NOT NULL, correo VARCHAR(180) NOT NULL UNIQUE,
    telefono VARCHAR(30), clave VARCHAR(100) NOT NULL,
    activo BOOLEAN NOT NULL DEFAULT TRUE, version_sesion BIGINT NOT NULL DEFAULT 1,
    creado TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
CREATE TABLE membresia (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    usuario_id BIGINT NOT NULL, edificio_id BIGINT,
    rol VARCHAR(20) NOT NULL, activo BOOLEAN NOT NULL DEFAULT TRUE,
    UNIQUE(usuario_id, edificio_id, rol),
    CHECK ((edificio_id IS NULL AND rol='SUPER') OR
           (edificio_id IS NOT NULL AND rol IN ('RESIDENTE','ADMIN','CONSERJE'))),
    FOREIGN KEY (usuario_id) REFERENCES usuario(id), FOREIGN KEY (edificio_id) REFERENCES edificio(id)
);
CREATE TABLE torre (
    id BIGINT AUTO_INCREMENT PRIMARY KEY, edificio_id BIGINT NOT NULL,
    nombre VARCHAR(80) NOT NULL, UNIQUE(edificio_id,nombre),
    FOREIGN KEY (edificio_id) REFERENCES edificio(id)
);
CREATE TABLE unidad (
    id BIGINT AUTO_INCREMENT PRIMARY KEY, edificio_id BIGINT NOT NULL, torre_id BIGINT NOT NULL,
    numero VARCHAR(30) NOT NULL, piso VARCHAR(20), bodega VARCHAR(40), estacionamiento VARCHAR(40),
    activo BOOLEAN NOT NULL DEFAULT TRUE, UNIQUE(torre_id,numero),
    FOREIGN KEY (edificio_id) REFERENCES edificio(id), FOREIGN KEY (torre_id) REFERENCES torre(id)
);
CREATE TABLE residente (
    id BIGINT AUTO_INCREMENT PRIMARY KEY, edificio_id BIGINT NOT NULL, unidad_id BIGINT NOT NULL,
    usuario_id BIGINT, nombre VARCHAR(120) NOT NULL, correo VARCHAR(180), telefono VARCHAR(30),
    relacion VARCHAR(25) NOT NULL, ingreso DATE NOT NULL, termino DATE,
    autoriza BOOLEAN NOT NULL DEFAULT FALSE, activo BOOLEAN NOT NULL DEFAULT TRUE,
    FOREIGN KEY (edificio_id) REFERENCES edificio(id), FOREIGN KEY (unidad_id) REFERENCES unidad(id),
    FOREIGN KEY (usuario_id) REFERENCES usuario(id)
);
CREATE INDEX idx_residente_user ON residente(edificio_id,usuario_id,activo,unidad_id);
CREATE TABLE auditoria (
    id BIGINT AUTO_INCREMENT PRIMARY KEY, edificio_id BIGINT, usuario_id BIGINT,
    accion VARCHAR(100) NOT NULL, entidad VARCHAR(80) NOT NULL, registro BIGINT NOT NULL,
    detalle VARCHAR(500), fecha DATETIME NOT NULL,
    FOREIGN KEY (edificio_id) REFERENCES edificio(id), FOREIGN KEY (usuario_id) REFERENCES usuario(id)
);
CREATE INDEX idx_auditoria ON auditoria(edificio_id,fecha);
CREATE TABLE intento (
    id BIGINT AUTO_INCREMENT PRIMARY KEY, origen VARCHAR(64) NOT NULL, cuenta VARCHAR(64) NOT NULL,
    operacion VARCHAR(20) NOT NULL, exito BOOLEAN NOT NULL, instante BIGINT NOT NULL
);
CREATE INDEX idx_intento ON intento(instante,operacion);
CREATE TABLE recuperacion (
    token_hash VARCHAR(64) PRIMARY KEY, usuario_id BIGINT NOT NULL, expira BIGINT NOT NULL,
    FOREIGN KEY (usuario_id) REFERENCES usuario(id)
);
CREATE TABLE aviso (
    id BIGINT AUTO_INCREMENT PRIMARY KEY, edificio_id BIGINT NOT NULL, usuario_id BIGINT NOT NULL,
    titulo VARCHAR(160) NOT NULL, mensaje VARCHAR(2000) NOT NULL, fecha DATETIME NOT NULL,
    leido BOOLEAN NOT NULL DEFAULT FALSE, envio VARCHAR(20) NOT NULL DEFAULT 'Pendiente',
    intentos INT NOT NULL DEFAULT 0, proximo BIGINT NOT NULL DEFAULT 0, error_envio VARCHAR(80),
    FOREIGN KEY (edificio_id) REFERENCES edificio(id), FOREIGN KEY (usuario_id) REFERENCES usuario(id)
);
CREATE INDEX idx_aviso ON aviso(edificio_id,usuario_id,fecha);
CREATE INDEX idx_envio ON aviso(envio,proximo);
