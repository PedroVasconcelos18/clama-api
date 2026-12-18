package me.clama.contato.web;

import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static me.clama.conta.web.Navegador.json;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.boot.test.context.SpringBootTest.WebEnvironment.RANDOM_PORT;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import java.net.http.HttpResponse;
import java.util.LinkedHashMap;
import me.clama.BancoDeTeste;
import me.clama.CaixaDeSaidaEmMemoria;
import me.clama.EmailDeTeste;
import me.clama.conta.web.Navegador;
import me.clama.infra.seguranca.LimiteDeTaxa;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@SpringBootTest(webEnvironment = RANDOM_PORT)
@Import({BancoDeTeste.class, EmailDeTeste.class})
class ContatoTest {

	static final WireMockServer TURNSTILE = new WireMockServer(WireMockConfiguration.options().dynamicPort());

	static {
		TURNSTILE.start();
	}

	@DynamicPropertySource
	static void turnstile(DynamicPropertyRegistry r) {
		r.add("clama.turnstile.url", () -> TURNSTILE.baseUrl() + "/siteverify");
		r.add("clama.turnstile.secret", () -> "segredo-de-teste");
	}

	@LocalServerPort int porta;
	@Autowired LimiteDeTaxa limite;
	@Autowired CaixaDeSaidaEmMemoria caixa;
	@Value("${clama.alerta.email-admin}") String admin;

	@BeforeEach
	@AfterEach
	void limpar() {
		limite.limpar();
		caixa.limpar();
		caixa.falhar(false);
		TURNSTILE.resetAll();
		TURNSTILE.stubFor(post("/siteverify").willReturn(okJson("{\"success\":true}")));
	}

	private HttpResponse<String> enviar(boolean consentimento) throws Exception {
		var nav = new Navegador(porta);
		nav.get("/api/auth/eu"); // CSRF
		var corpo = new LinkedHashMap<String, Object>();
		corpo.put("nome", "Maria <b>Souza</b>");
		corpo.put("email", "maria@exemplo.com");
		corpo.put("assunto", "Parceria");
		corpo.put("mensagem", "Quero conversar sobre uma parceria com a igreja.");
		corpo.put("consentimento", consentimento);
		corpo.put("turnstileToken", "token-ok");
		return nav.post("/api/contato", Navegador.JSON.writeValueAsString(corpo));
	}

	@Test
	void mensagemViraEmailAoAdminComResponderParaNaPessoa() throws Exception {
		var res = enviar(true);
		assertThat(res.statusCode()).as(res.body()).isEqualTo(200);
		assertThat(json(res).get("mensagemPastoral").asString()).isEqualTo(ContatoController.ENVIADA);
		assertThat(caixa.enviados()).singleElement().satisfies(e -> {
			assertThat(e.email().para()).isEqualTo(admin);
			assertThat(e.email().responderPara()).isEqualTo("maria@exemplo.com");
			assertThat(e.email().assunto()).isEqualTo("[Contato] Parceria — Maria <b>Souza</b>");
			assertThat(e.email().html()).contains("Maria &lt;b&gt;Souza&lt;/b&gt;").doesNotContain("<b>Souza");
		});
	}

	@Test
	void semConsentimentoNaoEnvia() throws Exception {
		assertThat(enviar(false).statusCode()).isEqualTo(400);
		assertThat(caixa.enviados()).isEmpty();
	}

	@Test
	void captchaRecusadoNaoEnvia() throws Exception {
		TURNSTILE.resetAll();
		TURNSTILE.stubFor(post("/siteverify").willReturn(okJson("{\"success\":false}")));
		var res = enviar(true);
		assertThat(res.statusCode()).isEqualTo(400);
		assertThat(json(res).get("codigo").asString()).isEqualTo("captcha_invalido");
		assertThat(caixa.enviados()).isEmpty();
	}

	@Test
	void resendForaDoArVira503ComCaminhoAlternativo() throws Exception {
		caixa.falhar(true);
		var res = enviar(true);
		assertThat(res.statusCode()).isEqualTo(503);
		assertThat(res.body()).contains("contato@clama.me");
	}
}
