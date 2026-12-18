package me.clama.infra.email;

/** Um e-mail pronto para sair: texto puro sempre, html opcional. {@code responderPara} nulo = o padrao do remetente. */
public record Email(String para, String assunto, String texto, String html, String responderPara) {

	public Email(String para, String assunto, String texto, String html) {
		this(para, assunto, texto, html, null);
	}
}
