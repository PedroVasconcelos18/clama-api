package me.clama.pedido.interno;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import me.clama.infra.email.EnviadorDeEmail;
import me.clama.infra.email.ModelosDeEmail;
import me.clama.infra.fila.Fila;
import me.clama.infra.fila.TipoDeJob;
import me.clama.infra.formato.Dinheiro;
import me.clama.pedido.StatusPedido;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;

/**
 * {@code lembrete-pix/<pedido>}: enfileirado na transacao que cria o pedido pago, roda {@code lembretePix} depois. Se o
 * pedido ainda aguarda o pagamento e e o mais novo do e-mail (quem refez o pedido abandonou este), manda um e-mail com o
 * link de volta para a pagina do Pix (chave {@code lembrete-pix/<pedido>}); senao nada. Log so com id e status.
 */
@Component
@EnableConfigurationProperties(JobLembretePix.Props.class)
class JobLembretePix extends TipoDeJob<UUID> {

	/** {@code clama.pedido.*}: {@code lembretePix} e a espera ate o lembrete; {@code frontendUrl} e a base do link. */
	@ConfigurationProperties("clama.pedido")
	record Props(@DefaultValue("30m") Duration lembretePix, @DefaultValue("http://localhost:5173") String frontendUrl) {}

	static final String NOME = "lembrete-pix";

	private static final Logger LOG = LoggerFactory.getLogger(JobLembretePix.class);

	private final Fila fila;
	private final PedidoRepository pedidos;
	private final ModelosDeEmail modelos;
	private final EnviadorDeEmail enviador;
	private final Clock relogio;
	private final Props props;

	JobLembretePix(@Lazy Fila fila, PedidoRepository pedidos, ModelosDeEmail modelos, EnviadorDeEmail enviador, Clock relogio,
			Props props) {
		super(NOME, UUID.class, new Retentativas(3, Duration.ofSeconds(30), 2.0));
		this.fila = fila;
		this.pedidos = pedidos;
		this.modelos = modelos;
		this.enviador = enviador;
		this.relogio = relogio;
		this.props = props;
	}

	/** Exige a transacao da criacao do pedido. */
	void agendar(UUID id) {
		fila.enfileirar(this, instancia(id), id, relogio.instant().plus(props.lembretePix()));
	}

	@Override
	protected void executar(UUID id, int tentativa) {
		var s = pedidos.status(id).orElse(null);
		if (s == null || s.status() != StatusPedido.AGUARDANDO_PAGAMENTO) {
			LOG.info("lembrete-pix: pedido em {}, nada feito (pedido_id={})", s == null ? "nenhum" : s.status(), id);
			return;
		}
		if (pedidos.temMaisNovoDoMesmoEmail(id)) {
			LOG.info("lembrete-pix: ha pedido mais novo do mesmo e-mail, nada feito (pedido_id={})", id);
			return;
		}
		var d = pedidos.doadores(List.of(id)).getFirst(); // decifra so nome e e-mail
		if (d.email() == null || d.email().isBlank()) {
			LOG.info("lembrete-pix: pedido anonimizado, nada feito (pedido_id={})", id);
			return;
		}
		var primeiro = d.nome() == null || d.nome().isBlank() ? "Amada" : d.nome().strip().split("\\s+")[0];
		var link = props.frontendUrl().replaceAll("/+$", "") + "/confirmacao?pedido_id=" + id;
		var email = modelos.montar(d.email(), "Seu Pix está esperando", "lembrete_pix",
				Map.of("primeiro_nome", primeiro, "valor", Dinheiro.reais(s.valorCentavos()), "link_pix", link));
		enviador.enviar(email, "lembrete-pix/" + id);
		LOG.info("lembrete-pix: e-mail enviado (pedido_id={})", id);
	}
}
