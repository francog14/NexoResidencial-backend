CREATE TABLE espacio (
    id BIGINT AUTO_INCREMENT PRIMARY KEY, edificio_id BIGINT NOT NULL, codigo VARCHAR(30) NOT NULL,
    activo BOOLEAN NOT NULL DEFAULT TRUE, UNIQUE (edificio_id,codigo),
    FOREIGN KEY (edificio_id) REFERENCES edificio(id)
);

-- Las bajas dejan activo a NULL. El índice permite tantas filas históricas como se necesiten.
CREATE TABLE vehiculo (
    id BIGINT AUTO_INCREMENT PRIMARY KEY, edificio_id BIGINT NOT NULL, residente_id BIGINT NOT NULL,
    patente VARCHAR(10) NOT NULL, marca VARCHAR(50), modelo VARCHAR(50), color VARCHAR(50), activo INT DEFAULT 1,
    UNIQUE (edificio_id,patente,activo),
    FOREIGN KEY (edificio_id) REFERENCES edificio(id), FOREIGN KEY (residente_id) REFERENCES residente(id)
);
CREATE TABLE permiso_visita (
    id BIGINT AUTO_INCREMENT PRIMARY KEY, edificio_id BIGINT NOT NULL, residente_id BIGINT NOT NULL,
    creador_id BIGINT NOT NULL, visitante VARCHAR(100) NOT NULL, tipo VARCHAR(20) NOT NULL,
    desde DATETIME NOT NULL, hasta DATETIME NOT NULL, dias VARCHAR(7), nota VARCHAR(500),
    aprobacion VARCHAR(300), estado VARCHAR(20) DEFAULT 'Autorizada' NOT NULL, motivo VARCHAR(300),
    FOREIGN KEY (edificio_id) REFERENCES edificio(id), FOREIGN KEY (residente_id) REFERENCES residente(id),
    FOREIGN KEY (creador_id) REFERENCES usuario(id)
);
CREATE TABLE ingreso (
    id BIGINT AUTO_INCREMENT PRIMARY KEY, edificio_id BIGINT NOT NULL, permiso_id BIGINT NOT NULL,
    espacio_id BIGINT, patente VARCHAR(10), recibio_id BIGINT NOT NULL, despidio_id BIGINT,
    entrada_ms BIGINT NOT NULL, salida_ms BIGINT, limite_ms BIGINT, aviso_ms BIGINT,
    extension_max INT, extension_min INT, motivo VARCHAR(300), aviso_enviado BOOLEAN DEFAULT FALSE NOT NULL,
    vencido_enviado BOOLEAN DEFAULT FALSE NOT NULL, activo INT DEFAULT 1,
    CHECK ((salida_ms IS NULL AND activo IS NOT NULL AND activo=1) OR (salida_ms IS NOT NULL AND activo IS NULL)),
    UNIQUE (permiso_id,activo), UNIQUE (edificio_id,patente,activo), UNIQUE (espacio_id,activo),
    FOREIGN KEY (edificio_id) REFERENCES edificio(id), FOREIGN KEY (permiso_id) REFERENCES permiso_visita(id),
    FOREIGN KEY (espacio_id) REFERENCES espacio(id), FOREIGN KEY (recibio_id) REFERENCES usuario(id),
    FOREIGN KEY (despidio_id) REFERENCES usuario(id)
);
CREATE INDEX idx_alerta ON ingreso(activo,vencido_enviado,limite_ms);
CREATE INDEX idx_ingreso ON ingreso(edificio_id,entrada_ms);
