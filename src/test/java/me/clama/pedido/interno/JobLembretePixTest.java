package me.clama.pedido.interno;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.UUID;
import me.clama.BancoDeTeste;
import me.clama.CaixaDeSaidaEmMemoria;
import me.clama.EmailDeTeste;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

/** O lembrete do Pix: um e-mail so enquanto o pedido aguarda o pagamento; depois, nada. */
@SpringBootTest
@Import({ BancoDeTeste.class, EmailDeTeste.class })
@ExtendWith(OutputCaptureExtension.class)
class JobLembretePixTest {

	@Autowired JobLembretePix job;
	@Autowired PedidoRepository pedidos;
	@Autowired CaixaDeSaidaEmMemoria caixa;
	@Autowired JdbcTemplate jdbc;

	@BeforeEach
	@AfterEach
	void limpar() {
		caixa.limpar();
		jdbc.update(BancoDeTeste.LIMPAR_FILA);
		jdbc.update("delete from pedido");
	}

	String email = "pix-" + UUID.randomUUID() + "@exemplo.com";

	Pedido pedido(String nome) {
		var plano = jdbc.queryForObject("select id from plano where tipo = 'VALOR_LIVRE'", Long.class);
		return pedidos.saveAndFlush(Pedido.novo(new Pedido.Dados(null, plano, null, 123450, nome, email, "52998224725", null, null, null,
				"Pela família", Instant.now(), null, "1", null), PedidoTest.HMAC, Instant.now()));
	}

	@Test
	void aguardandoPagamentoMandaUmEmailComOLinkDoPixSemPiiNoLog(CapturedOutput log) {
		var p = pedido("Maria Souza");
		job.executar(p.getId(), 0);

		var enviados = caixa.para(email);
		assertThat(enviados).hasSize(1);
		var e = enviados.getFirst();
		assertThat(e.chave()).isEqualTo("lembrete-pix/" + p.getId());
		assertThat(e.email().assunto()).isEqualTo("Seu Pix está esperando, Maria");
		var link = "http://localhost:5173/confirmacao?pedido_id=" + p.getId();
		assertThat(e.email().texto()).contains("Paz e bem, Maria.", "Falta só o Pix de R$ 1.234,50", link,
				"Se o Pix tiver vencido, é só gerar um novo nessa mesma página.");
		assertThat(e.email().html()).contains("Abrir meu Pix", "href=\"" + link + "\"", "R$ 1.234,50");
		assertThat(log.getAll()).contains(p.getId().toString()).doesNotContain(email, "Maria Souza");
	}

	@Test
	void semNomeUsaOFallback() {
		var p = pedido(" ");
		job.executar(p.getId(), 0);
		assertThat(caixa.para(email).getFirst().email().assunto()).isEqualTo("Seu Pix está esperando, Amada");
	}

	@Test
	void pagoOuInexistenteNaoMandaNada() {
		var p = pedido("Maria Souza");
		p.confirmarPagamento(Instant.now());
		pedidos.saveAndFlush(p);
		job.executar(p.getId(), 0);
		job.executar(UUID.randomUUID(), 0);
		assertThat(caixa.enviados()).isEmpty();
	}
}
