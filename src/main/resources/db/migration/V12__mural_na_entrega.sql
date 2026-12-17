-- Escolha de visibilidade feita na entrega (Onda 2). Nulo ou SO_EU = so a pessoa. ANONIMO/COM_NOME exigem o consentimento
-- proprio do mural (data em mural_consentido_em). A tarefa levar-ao-mural cria o clamor PENDENTE quando a oracao fica
-- pronta e a triagem nao deu risco, e marca mural_enviado_em (uma vez so: revogar ou expirar nao recria).
ALTER TABLE pedido ADD COLUMN mural_visibilidade varchar(10)
    CHECK (mural_visibilidade IS NULL OR mural_visibilidade IN ('SO_EU', 'ANONIMO', 'COM_NOME')),
  ADD COLUMN mural_consentido_em timestamptz,
  ADD COLUMN mural_enviado_em timestamptz;
CREATE INDEX pedido_mural_pendente_ix ON pedido (criado_em)
  WHERE mural_visibilidade IN ('ANONIMO', 'COM_NOME') AND mural_enviado_em IS NULL;
