package me.clama.contato.web;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Duration;
import java.util.UUID;
import me.clama.infra.antibot.Turnstile;
import me.clama.infra.email.EnviadorDeEmail;
import me.clama.infra.seguranca.ClienteIp;
import me.clama.infra.seguranca.LimiteDeTaxa;
import me.clama.infra.seguranca.LimiteDeTaxa.Cota;
import me.clama.infra.web.ErroDeNegocio;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.util.HtmlUtils;

/**
 * POST /api/contato: o formulario da pagina /contato vira um e-mail para o admin, com responder-para no e-mail de quem
 * escreveu. Envio sincrono: se a Resend falhar, a pessoa fica sabendo e o texto continua na tela dela.
 */
@RestController
class ContatoController {

	private static final Logger LOG = LoggerFactory.getLogger(ContatoController.class);

	static final String CAPTCHA = "Verificação anti-robô falhou. Atualize a página e tente de novo.";
	static final String ENVIADA = "Recebemos sua mensagem. Vamos responder no e-mail que você informou.";
	static final String FALHOU = "Não conseguimos enviar agora. Tente de novo em instantes ou escreva para contato@clama.me.";

	record MensagemDeContato(@NotBlank @Size(max = 120) String nome, @NotBlank @Email @Size(max = 254) String email,
			@Size(max = 80) String assunto, @NotBlank @Size(min = 10, max = 5000) String mensagem,
			@AssertTrue boolean consentimento, @Size(max = 2048) String turnstileToken) {}

	record Resposta(String mensagemPastoral) {}

	private final EnviadorDeEmail email;
	private final Turnstile turnstile;
	private final LimiteDeTaxa limite;
	private final String destino;

	ContatoController(EnviadorDeEmail email, Turnstile turnstile, LimiteDeTaxa limite,
			@Value("${clama.alerta.email-admin}") String destino) {
		this.email = email;
		this.turnstile = turnstile;
		this.limite = limite;
		this.destino = destino;
	}

	@PostMapping("/api/contato")
	Resposta enviar(@Valid @RequestBody MensagemDeContato m, HttpServletRequest req) {
		var ip = ClienteIp.de(req);
		limite.exigir(new Cota("contato:ip:" + ip, 5, Duration.ofHours(1)));
		if (!turnstile.verificar(m.turnstileToken(), ip)) {
			throw new ErroDeNegocio(HttpStatus.BAD_REQUEST, "captcha_invalido", "Token Turnstile inválido", CAPTCHA);
		}
		var assunto = m.assunto() == null || m.assunto().isBlank() ? "Outro assunto" : m.assunto().strip();
		var nome = m.nome().strip();
		var texto = "Nome: " + nome + "\nE-mail: " + m.email() + "\nAssunto: " + assunto + "\n\nMensagem:\n" + m.mensagem()
				+ "\n\n—\nEnviado pelo formulário de clama.me/contato";
		var html = "<p><b>Nome:</b> " + HtmlUtils.htmlEscape(nome) + "<br><b>E-mail:</b> " + HtmlUtils.htmlEscape(m.email())
				+ "<br><b>Assunto:</b> " + HtmlUtils.htmlEscape(assunto) + "</p><div style=\"white-space:pre-wrap\">"
				+ HtmlUtils.htmlEscape(m.mensagem()) + "</div><p style=\"color:#888\">Enviado pelo formulário de clama.me/contato</p>";
		try {
			email.enviar(new me.clama.infra.email.Email(destino, "[Contato] " + assunto + " — " + nome, texto, html, m.email()),
					"contato:" + UUID.randomUUID());
		} catch (RuntimeException e) {
			LOG.error("contato: e-mail ao admin falhou", e);
			throw new ErroDeNegocio(HttpStatus.SERVICE_UNAVAILABLE, "envio_falhou", "Falha ao enviar o contato", FALHOU);
		}
		return new Resposta(ENVIADA);
	}
}
