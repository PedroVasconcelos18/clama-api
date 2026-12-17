-- Onda 2 da v2: mural de intercessao. O que vai ao mural e uma copia (trecho) que a propria pessoa escreve a partir do
-- clamor; nunca o texto cifrado do pedido. Publicar exige conta e consentimento proprio (LGPD, dado sensivel).
-- Conta ou pedido apagados levam o trecho junto (CASCADE). A purga (purgar-mural) apaga 30 dias depois.
CREATE TABLE mural_clamor (
  id bigserial PRIMARY KEY,
  pedido_id uuid NOT NULL UNIQUE REFERENCES pedido (id) ON DELETE CASCADE,
  usuario_id bigint NOT NULL REFERENCES usuario (id) ON DELETE CASCADE,
  trecho text NOT NULL CHECK (char_length(trecho) BETWEEN 10 AND 600),
  tema varchar(20),
  com_nome boolean NOT NULL,
  status varchar(12) NOT NULL CHECK (status IN ('PENDENTE', 'PUBLICADO', 'RECUSADO')),
  sinalizado boolean NOT NULL, -- heuristica de dados pessoais (numeros longos, e-mail, link): sobe na fila do admin
  denunciado boolean NOT NULL DEFAULT false, -- voltou a fila por denuncia
  motivo_recusa varchar(300),
  consentimento_versao varchar(20) NOT NULL,
  consentido_em timestamptz NOT NULL,
  criado_em timestamptz NOT NULL,
  publicado_em timestamptz,
  expira_em timestamptz
);
CREATE INDEX mural_clamor_publicado_ix ON mural_clamor (publicado_em DESC) WHERE status = 'PUBLICADO';
CREATE INDEX mural_clamor_usuario_ix ON mural_clamor (usuario_id);

-- Uma oracao por conta por clamor. palavra: indice da frase pronta (MuralApi.PALAVRAS), nulo = so orou.
CREATE TABLE mural_oracao (
  clamor_id bigint NOT NULL REFERENCES mural_clamor (id) ON DELETE CASCADE,
  usuario_id bigint NOT NULL REFERENCES usuario (id) ON DELETE CASCADE,
  palavra smallint CHECK (palavra IS NULL OR palavra BETWEEN 0 AND 2),
  criado_em timestamptz NOT NULL,
  PRIMARY KEY (clamor_id, usuario_id)
);
CREATE INDEX mural_oracao_usuario_ix ON mural_oracao (usuario_id);
CREATE INDEX mural_oracao_criado_ix ON mural_oracao (criado_em);
