-- Operaciones de conserjería y comunicaciones. Fechas locales de America/Santiago.
CREATE TABLE encomienda (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    edificio_id BIGINT NOT NULL,
    residente_id BIGINT NOT NULL,
    unidad_id BIGINT NOT NULL,
    empresa VARCHAR(100) NOT NULL,
    observaciones VARCHAR(500),
    fecha DATETIME NOT NULL,
    recibido_por BIGINT NOT NULL,
    estado VARCHAR(16) NOT NULL DEFAULT 'Recibida',
    retirado_por VARCHAR(120),
    motivo VARCHAR(300),
    finalizado_por BIGINT,
    finalizado_en DATETIME,
    CHECK (estado IN ('Recibida','Retirada','Devuelta','Cancelada')),
    FOREIGN KEY (edificio_id) REFERENCES edificio(id),
    FOREIGN KEY (residente_id) REFERENCES residente(id),
    FOREIGN KEY (unidad_id) REFERENCES unidad(id),
    FOREIGN KEY (recibido_por) REFERENCES usuario(id),
    FOREIGN KEY (finalizado_por) REFERENCES usuario(id)
);
CREATE INDEX idx_encomienda_estado ON encomienda (edificio_id,estado,fecha);
CREATE INDEX idx_encomienda_residente ON encomienda (edificio_id,residente_id);

-- Los casos comparten historial y prioridad. Los incidentes son internos,
-- mientras que un reclamo o solicitud requiere una unidad y un autor.
CREATE TABLE caso (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    edificio_id BIGINT NOT NULL,
    unidad_id BIGINT,
    autor_id BIGINT NOT NULL,
    tipo VARCHAR(16) NOT NULL,
    categoria VARCHAR(50) NOT NULL,
    prioridad VARCHAR(12) NOT NULL,
    titulo VARCHAR(120) NOT NULL,
    descripcion VARCHAR(3000) NOT NULL,
    turno VARCHAR(16),
    estado VARCHAR(24) NOT NULL,
    fecha DATETIME NOT NULL,
    creado_en DATETIME NOT NULL,
    actualizado_en DATETIME NOT NULL,
    CHECK (tipo IN ('Solicitud','Reclamo','Incidente')),
    CHECK (prioridad IN ('Baja','Normal','Alta','Urgente')),
    CHECK (tipo='Incidente' OR unidad_id IS NOT NULL),
    UNIQUE (edificio_id,id),
    FOREIGN KEY (edificio_id) REFERENCES edificio(id),
    FOREIGN KEY (unidad_id) REFERENCES unidad(id),
    FOREIGN KEY (autor_id) REFERENCES usuario(id)
);
CREATE INDEX idx_caso_bandeja ON caso (edificio_id,tipo,estado,actualizado_en);
CREATE INDEX idx_caso_autor ON caso (edificio_id,autor_id);
CREATE TABLE caso_respuesta (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    edificio_id BIGINT NOT NULL,
    caso_id BIGINT NOT NULL,
    autor_id BIGINT NOT NULL,
    fecha DATETIME NOT NULL,
    estado VARCHAR(24) NOT NULL,
    prioridad VARCHAR(12) NOT NULL,
    comentario VARCHAR(2000) NOT NULL,
    FOREIGN KEY (autor_id) REFERENCES usuario(id),
    FOREIGN KEY (edificio_id,caso_id) REFERENCES caso(edificio_id,id)
);
CREATE INDEX idx_caso_respuesta ON caso_respuesta (edificio_id,caso_id,id);

CREATE TABLE comunicado (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    edificio_id BIGINT NOT NULL,
    autor_id BIGINT NOT NULL,
    destino VARCHAR(24) NOT NULL,
    torre_id BIGINT,
    titulo VARCHAR(120) NOT NULL,
    mensaje VARCHAR(4000) NOT NULL,
    importante BOOLEAN NOT NULL,
    creado_en DATETIME NOT NULL,
    fecha DATETIME NOT NULL,
    vence DATETIME,
    aviso_en DATETIME,
    retirado_en DATETIME,
    retirado_por BIGINT,
    motivo VARCHAR(300),
    CHECK (vence IS NULL OR vence > fecha),
    UNIQUE (edificio_id,id),
    FOREIGN KEY (edificio_id) REFERENCES edificio(id),
    FOREIGN KEY (autor_id) REFERENCES usuario(id),
    FOREIGN KEY (torre_id) REFERENCES torre(id),
    FOREIGN KEY (retirado_por) REFERENCES usuario(id)
);
CREATE INDEX idx_comunicado_bandeja ON comunicado (edificio_id,fecha);
CREATE INDEX idx_comunicado_difusion ON comunicado (aviso_en,retirado_en,fecha);
CREATE TABLE comunicado_unidad (
    edificio_id BIGINT NOT NULL,
    comunicado_id BIGINT NOT NULL,
    unidad_id BIGINT NOT NULL,
    PRIMARY KEY (edificio_id,comunicado_id,unidad_id),
    FOREIGN KEY (unidad_id) REFERENCES unidad(id),
    FOREIGN KEY (edificio_id,comunicado_id) REFERENCES comunicado(edificio_id,id)
);
