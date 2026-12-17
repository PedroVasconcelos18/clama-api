package me.clama.pedido;

import java.time.Instant;
import java.util.UUID;

/**
 * Pedido que pediu o mural na entrega e ja tem a oracao pronta e a triagem feita. {@code texto}: o clamor decifrado (nulo se
 * purgado). PII: nunca logar.
 */
public record EscolhaDoMural(UUID id, Long dono, String tema, boolean comNome, Instant consentidoEm, boolean risco, String texto) {
	@Override
	public String toString() {
		return "EscolhaDoMural[" + id + "]";
	}
}
