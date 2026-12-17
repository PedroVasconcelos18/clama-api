package me.clama.pedido.interno;

import static me.clama.pedido.StatusPedido.*;

import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.EnumSet;
import java.util.Set;
import java.util.UUID;
import me.clama.infra.cripto.CampoCifrado;
import me.clama.infra.cripto.HmacDeIdentificador;
import me.clama.pedido.StatusPedido;
import me.clama.infra.web.ErroDeNegocio;
import me.clama.pedido.TransicaoInvalidaException;
import org.hibernate.annotations.DynamicUpdate;

/**
 * O status so muda pelos metodos de intencao abaixo. {@code @DynamicUpdate}: mudar o status nao regrava as colunas
 * cifradas (cada cifragem tem nonce novo, entao regravar trocaria o texto cifrado de todas).
 */
@Entity
@Table(name = "pedido")
@DynamicUpdate
public class Pedido {

	/** Dados de um pedido novo. O {@code toString} nao imprime nada (e quase tudo PII). */
	public record Dados(Long usuarioId, Long planoId, Long instituicaoId, long valorCentavos, String nome, String email,
			String cpfCnpj, String telefone, Short idade, String sexo, String pedidoOracao, Instant consentidoEm,
			String consentimentoIp, String consentimentoVersao, String tema) {
		@Override
		public String toString() {
			return "Pedido.Dados[...]";
		}
	}

	@Id
	@GeneratedValue(strategy = GenerationType.UUID)
	private UUID id;

	private Long usuarioId;
	private Long planoId;
	private Long instituicaoId;

	@Enumerated(EnumType.STRING)
	private StatusPedido status;

	private long valorCentavos;
	private boolean gratuito;

	@Convert(converter = CampoCifrado.class)
	private String nome;

	@Convert(converter = CampoCifrado.class)
	private String email;

	private String emailHmac;

	@Convert(converter = CampoCifrado.class)
	private String cpfCnpj;

	private String cpfHmac;

	@Convert(converter = CampoCifrado.class)
	private String telefone;

	private Short idade;
	private String sexo;
	private String tema; // categoria fixa, nao texto livre: fica em claro

	@Convert(converter = CampoCifrado.class)
	private String pedidoOracao;

	@Convert(converter = CampoCifrado.class)
	private String oracao;

	/** Triagem de crise; nulo enquanto nao triado. Sai do texto do pedido: some com ele (purga, anonimizacao). */
	private Boolean risco;

	private Instant consentidoEm;
	private String consentimentoIp;
	private String consentimentoVersao;

	/** Codigo curto do motivo ({@code credit_balance}, {@code pedido_preso}, {@code falha_envio}...), nunca texto livre nem mensagem de excecao. */
	private String ultimoErro;
	private int tentativas;
	private Instant criadoEm;
	private Instant atualizadoEm;

	/** Metricas (D14): marcados uma vez cada, pelo proprio pedido. */
	private Instant pagoEm;
	private Instant enviadaEm;

	/** Mural (Onda 2): a escolha da entrega, o consentimento dela e quando o clamor foi levado a fila do mural. */
	private String muralVisibilidade;
	private Instant muralConsentidoEm;
	private Instant muralEnviadoEm;

	protected Pedido() {}

	/** Pedido pago depois: nasce AGUARDANDO_PAGAMENTO. Os HMACs de busca saem do e-mail e do CPF/CNPJ (nulo se nao informado). */
	public static Pedido novo(Dados d, HmacDeIdentificador hmac, Instant agora) {
		if (d.valorCentavos() < 0) throw new IllegalArgumentException("Valor negativo.");
		var p = new Pedido();
		p.usuarioId = d.usuarioId();
		p.planoId = d.planoId();
		p.instituicaoId = d.instituicaoId();
		p.valorCentavos = d.valorCentavos();
		p.nome = d.nome();
		p.email = d.email();
		p.emailHmac = hmac.email(d.email());
		p.cpfCnpj = d.cpfCnpj();
		p.cpfHmac = d.cpfCnpj() == null || d.cpfCnpj().isBlank() ? null : hmac.cpf(d.cpfCnpj());
		p.telefone = d.telefone();
		p.idade = d.idade();
		p.sexo = d.sexo();
		p.tema = d.tema();
		p.pedidoOracao = d.pedidoOracao();
		p.consentidoEm = d.consentidoEm();
		p.consentimentoIp = d.consentimentoIp();
		p.consentimentoVersao = d.consentimentoVersao();
		p.status = AGUARDANDO_PAGAMENTO;
		p.criadoEm = p.atualizadoEm = agora.truncatedTo(ChronoUnit.MICROS); // o timestamptz guarda micro
		return p;
	}

	/** Pedido gratuito do logado: nasce PAGO ("pronto para gerar"), valor 0. */
	public static Pedido gratuito(Dados d, HmacDeIdentificador hmac, Instant agora) {
		var p = novo(d, hmac, agora);
		p.concederGratuidade(agora);
		return p;
	}

	/** Freemium: nasce AGUARDANDO_CONFIRMACAO_EMAIL, gratuito e de valor 0, sem dono e sem evento. */
	public static Pedido freemium(Dados d, HmacDeIdentificador hmac, Instant agora) {
		if (d.valorCentavos() != 0) throw new IllegalArgumentException("Pedido freemium tem valor 0.");
		var p = novo(d, hmac, agora);
		p.status = AGUARDANDO_CONFIRMACAO_EMAIL;
		p.gratuito = true;
		return p;
	}

	private void ir(StatusPedido para, String acao, Set<StatusPedido> de, Instant agora) {
		if (!de.contains(status)) throw new TransicaoInvalidaException(status, acao);
		status = para;
		atualizadoEm = agora.truncatedTo(ChronoUnit.MICROS);
	}

	public void confirmarPagamento(Instant agora) {
		ir(PAGO, "confirmar pagamento", EnumSet.of(AGUARDANDO_PAGAMENTO), agora);
		pagoEm = atualizadoEm;
	}

	public void concederGratuidade(Instant agora) {
		ir(PAGO, "conceder gratuidade", EnumSet.of(AGUARDANDO_PAGAMENTO), agora);
		pagoEm = atualizadoEm;
		gratuito = true;
		valorCentavos = 0;
	}

	/** Freemium: e-mail confirmado; vai a PAGO ("pronto para gerar", como o gratuito logado). */
	public void confirmarEmail(Instant agora) {
		ir(PAGO, "confirmar e-mail", EnumSet.of(AGUARDANDO_CONFIRMACAO_EMAIL), agora);
		pagoEm = atualizadoEm;
	}

	/** Freemium: o link nunca foi usado; terminal. */
	public void expirarConfirmacao(Instant agora) {
		ir(CONFIRMACAO_EXPIRADA, "expirar confirmacao", EnumSet.of(AGUARDANDO_CONFIRMACAO_EMAIL), agora);
	}

	public void iniciarGeracao(Instant agora) {
		ir(GERANDO_ORACAO, "iniciar geracao", EnumSet.of(PAGO, AGUARDANDO_NOVA_TENTATIVA, GERANDO_ORACAO), agora);
	}

	public void registrarOracao(String texto, Instant agora) {
		if (texto == null || texto.isBlank()) throw new IllegalArgumentException("Oracao vazia.");
		ir(ORACAO_GERADA, "registrar oracao", EnumSet.of(GERANDO_ORACAO), agora);
		oracao = texto;
		ultimoErro = null;
	}

	public void agendarNovaTentativa(String erro, Instant agora) {
		ir(AGUARDANDO_NOVA_TENTATIVA, "agendar nova tentativa", EnumSet.of(GERANDO_ORACAO), agora);
		tentativas++;
		ultimoErro = codigo(erro);
	}

	public void falhar(String motivo, Instant agora) {
		ir(ERRO, "falhar", EnumSet.of(PAGO, GERANDO_ORACAO, AGUARDANDO_NOVA_TENTATIVA, ORACAO_GERADA), agora);
		ultimoErro = codigo(motivo);
	}

	/** No reenvio o pedido ja esta ENVIADA: fica como esta. */
	public void marcarEnviado(Instant agora) {
		ir(ENVIADA, "marcar enviado", EnumSet.of(ORACAO_GERADA, ENVIADA), agora);
		if (enviadaEm == null) enviadaEm = atualizadoEm; // so o primeiro envio (D14)
	}

	/** ERRO com oracao volta a ORACAO_GERADA; ENVIADA e ORACAO_GERADA ficam como estao. */
	public void solicitarReenvio(Instant agora) {
		if (oracao == null) throw new TransicaoInvalidaException(status, "reenviar sem oracao");
		ir(status == ERRO ? ORACAO_GERADA : status, "reenviar", EnumSet.of(ENVIADA, ORACAO_GERADA, ERRO), agora);
	}

	/** ERRO sem oracao volta a PAGO, com tentativas e erro zerados. */
	public void solicitarRegeneracao(Instant agora) {
		if (oracao != null) throw new TransicaoInvalidaException(status, "regenerar oracao ja gerada");
		ir(PAGO, "regenerar", EnumSet.of(ERRO), agora);
		tentativas = 0;
		ultimoErro = null;
	}

	private static String codigo(String c) {
		if (c == null || c.isBlank() || c.length() > 60) throw new IllegalArgumentException("ultimo_erro e um codigo curto (ate 60), nao texto livre.");
		return c;
	}

	/** Resultado da triagem de crise. Nao e transicao: status e {@code atualizadoEm} ficam. */
	public void registrarTriagem(boolean risco) {
		this.risco = risco;
	}

	/** Troca o e-mail e recalcula o hash de busca. */
	public void alterarEmail(String email, HmacDeIdentificador hmac) {
		this.email = email;
		this.emailHmac = hmac.email(email);
	}

	/**
	 * Correcao de dados pelo admin; nulo = deixa. Devolve os nomes dos campos que mudaram de fato. O status nao se toca.
	 * Freemium pendente nao troca de e-mail: a confirmacao vincularia a conta do e-mail novo e devolveria o token de
	 * senha dela a quem tem o link (409 {@code correcao_bloqueada}). Os outros campos seguem corrigiveis.
	 */
	public java.util.List<String> corrigirDados(me.clama.pedido.CorrecaoDeDados c, HmacDeIdentificador hmac) {
		if (status == AGUARDANDO_CONFIRMACAO_EMAIL && c.email() != null && !c.email().equals(email)) {
			throw new ErroDeNegocio(org.springframework.http.HttpStatus.CONFLICT, "correcao_bloqueada", "E-mail de freemium pendente nao se corrige.",
					"Este pedido ainda aguarda a confirmação do e-mail. Peça para a pessoa fazer um novo pedido com o e-mail certo.");
		}
		var mudou = new java.util.ArrayList<String>();
		if (c.nome() != null && !c.nome().equals(nome)) { nome = c.nome(); mudou.add("nome"); }
		if (c.email() != null && !c.email().equals(email)) { alterarEmail(c.email(), hmac); mudou.add("email"); }
		if (c.telefone() != null) {
			var novo = c.telefone().isBlank() ? null : c.telefone();
			if (!java.util.Objects.equals(novo, telefone)) { telefone = novo; mudou.add("telefone"); }
		}
		if (c.idade() != null && !c.idade().equals(idade)) { idade = c.idade(); mudou.add("idade"); }
		if (c.sexo() != null && !c.sexo().equals(sexo)) { sexo = c.sexo(); mudou.add("sexo"); }
		if (c.pedidoOracao() != null && !c.pedidoOracao().equals(pedidoOracao)) { pedidoOracao = c.pedidoOracao(); mudou.add("pedidoOracao"); }
		return mudou;
	}

	/**
	 * Exclusao LGPD de pedido que o registro contabil manda manter: fica status, valor, plano, instituicao e datas; vai
	 * toda a PII (e-mail e HMAC vazios porque as colunas sao NOT NULL), o texto, a oracao, o IP e o dono.
	 */
	/** Escolha da entrega: so ANONIMO e COM_NOME ficam (com a data do consentimento); o resto vale "so eu". */
	public void escolherMural(String visibilidade, Instant consentidoEm) {
		if ("ANONIMO".equals(visibilidade) || "COM_NOME".equals(visibilidade)) {
			this.muralVisibilidade = visibilidade;
			this.muralConsentidoEm = consentidoEm.truncatedTo(ChronoUnit.MICROS);
		}
	}

	/** A tarefa do mural ja tratou o pedido (levou a fila ou descartou): nunca de novo. */
	public void marcarEnviadoAoMural(Instant agora) {
		this.muralEnviadoEm = agora.truncatedTo(ChronoUnit.MICROS);
	}

	public void anonimizar() {
		muralVisibilidade = null;
		muralConsentidoEm = null;
		nome = "";
		email = "";
		emailHmac = "";
		cpfCnpj = null;
		cpfHmac = null;
		telefone = null;
		idade = null;
		sexo = null;
		pedidoOracao = null;
		oracao = null;
		risco = null;
		consentimentoIp = null;
		usuarioId = null;
	}

	/** Vincula o doador anonimo a conta criada ou achada no pagamento. */
	public void vincularUsuario(Long usuarioId) {
		this.usuarioId = usuarioId;
	}

	public UUID getId() { return id; }
	public Long getUsuarioId() { return usuarioId; }
	public Long getPlanoId() { return planoId; }
	public Long getInstituicaoId() { return instituicaoId; }
	public StatusPedido getStatus() { return status; }
	public long getValorCentavos() { return valorCentavos; }
	public boolean isGratuito() { return gratuito; }
	public String getNome() { return nome; }
	public String getEmail() { return email; }
	public String getEmailHmac() { return emailHmac; }
	public String getCpfCnpj() { return cpfCnpj; }
	public String getCpfHmac() { return cpfHmac; }
	public String getTelefone() { return telefone; }
	public Short getIdade() { return idade; }
	public String getSexo() { return sexo; }
	public String getTema() { return tema; }
	public String getPedidoOracao() { return pedidoOracao; }
	public String getOracao() { return oracao; }
	public Boolean getRisco() { return risco; }
	public String getMuralVisibilidade() { return muralVisibilidade; }
	public Instant getMuralConsentidoEm() { return muralConsentidoEm; }
	public Instant getConsentidoEm() { return consentidoEm; }
	public String getConsentimentoIp() { return consentimentoIp; }
	public String getConsentimentoVersao() { return consentimentoVersao; }
	public String getUltimoErro() { return ultimoErro; }
	public int getTentativas() { return tentativas; }
	public Instant getCriadoEm() { return criadoEm; }
	public Instant getAtualizadoEm() { return atualizadoEm; }
	public Instant getPagoEm() { return pagoEm; }
	public Instant getEnviadaEm() { return enviadaEm; }
}
