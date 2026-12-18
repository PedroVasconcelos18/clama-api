package me.clama.mural.interno;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import me.clama.conta.ContaApi;
import me.clama.infra.auditoria.Acao;
import me.clama.infra.auditoria.Auditoria;
import me.clama.infra.fila.TarefaRecorrente;
import me.clama.infra.seguranca.LimiteDeTaxa;
import me.clama.infra.seguranca.LimiteDeTaxa.Cota;
import me.clama.infra.web.ErroDeCampo;
import me.clama.infra.web.ErroDeNegocio;
import me.clama.pedido.PedidoApi;
import me.clama.pedido.StatusPedido;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Mural de intercessao. O trecho e escrito pela pessoa (o pedido cifrado nunca sai daqui), vai a fila do admin e so entao ao
 * ar, por 30 dias. Pedido com risco na triagem de crise nunca entra; sem triagem (pedido de antes da triagem, ou triagem que
 * falhou) entra sinalizado, para o admin ler com atencao. Orar exige conta: uma vez por
 * clamor, com uma das frases prontas ou sem frase. O autor ve quantas oracoes e quais frases, nunca quem mandou.
 */
@Service
public class Mural {

	public static final List<String> PALAVRAS = List.of("Estou orando por você", "Que a paz de Deus te alcance", "Você não está só");
	public static final String CONSENTIMENTO = "mural-1";
	public static final Duration NO_AR = Duration.ofDays(30);
	static final int MINIMO = 10;
	static final int MAXIMO = 600;
	public static final int POR_PAGINA = 12;

	static final String SEM_CONSENTIMENTO = "Para publicar no mural, marque que você concorda.";
	static final String TRECHO_CURTO = "Escreva um pouquinho mais para quem vai orar por você.";
	static final String TRECHO_LONGO = "O texto do mural pode ter até 600 caracteres. Encurte um pouco, por favor.";
	static final String NAO_ENCONTRADO = "Não encontramos esse clamor.";
	static final String CEDO = "Seu clamor pode ir ao mural assim que a sua oração estiver pronta.";
	public static final String RISCO = "Neste momento, preferimos não levar este clamor ao mural. Se você estiver passando por um momento difícil, o CVV atende 24 horas pelo 188, de graça.";
	static final String JA_ENVIADO = "Este clamor já está no mural ou aguardando a nossa leitura.";
	static final String PROPRIO = "Este clamor é seu. Que tal orar por outra pessoa?";
	static final String CALMA = "Calma! Aguarde um momento antes de tentar de novo.";

	/** Numero longo (telefone, CPF), e-mail ou link: o admin olha primeiro. A moderacao humana le tudo de qualquer jeito. */
	private static final Pattern DADO_PESSOAL = Pattern.compile("\\d[\\d\\s.()/-]{6,}\\d|\\S+@\\S+\\.\\S+|https?://|www\\.", Pattern.CASE_INSENSITIVE);
	private static final Set<StatusPedido> COM_ORACAO = Set.of(StatusPedido.ORACAO_GERADA, StatusPedido.ENVIADA);

	/** CartaoDoMural publico: o nome so com {@code comNome}; nunca id de conta nem de pedido. */
	public record CartaoDoMural(Long id, String tema, String trecho, String autor, Instant publicadoEm, long oracoes, boolean orei, boolean meu) {}

	/** {@code total}: clamores no ar (com o filtro de tema); {@code temMais}: ha outra pagina depois desta. */
	public record PaginaDoMural(long oracoesHoje, List<CartaoDoMural> itens, long total, boolean temMais) {}

	/** Como o autor ve o proprio clamor na jornada. {@code palavras}: frase -> quantas vezes. */
	public record MeuClamor(Long id, UUID pedidoId, String status, String trecho, boolean comNome, String motivoRecusa,
			Instant publicadoEm, Instant expiraEm, long oracoes, Map<String, Long> palavras) {}

	public record ClamorParaAdmin(Long id, String tema, String trecho, boolean comNome, String autor, boolean sinalizado,
			boolean denunciado, String status, String motivoRecusa, Instant criadoEm, Instant publicadoEm) {}

	public record OracaoNoMural(boolean orei, long oracoes) {}

	private record LinhaPublica(Long id, String tema, String trecho, Long usuario, boolean comNome, Instant publicadoEm, long oracoes, boolean orei) {}

	private record LinhaDeAdmin(Long id, String tema, String trecho, boolean comNome, Long usuario, boolean sinalizado, boolean denunciado,
			String status, String motivoRecusa, Instant criadoEm, Instant publicadoEm) {}

	private final JdbcClient jdbc;
	private final PedidoApi pedidos;
	private final ContaApi conta;
	private final LimiteDeTaxa limite;
	private final LimiteDeTaxa limiteDeLeitura = new LimiteDeTaxa();
	private final Auditoria auditoria;
	private final Clock relogio;

	Mural(JdbcClient jdbc, PedidoApi pedidos, ContaApi conta, LimiteDeTaxa limite, Auditoria auditoria, Clock relogio) {
		this.jdbc = jdbc;
		this.pedidos = pedidos;
		this.conta = conta;
		this.limite = limite;
		this.auditoria = auditoria;
		this.relogio = relogio;
	}

	// --- publico ---

	/**
	 * Os {@link #POR_PAGINA} mais recentes no ar; {@code viewer} nulo = anonimo. Proxima pagina: {@code antesDe} e
	 * {@code antesId} do ultimo cartao (cursor, para um clamor novo no topo nao repetir cartao na pagina seguinte).
	 */
	@Transactional(readOnly = true)
	public PaginaDoMural listar(Long viewer, String tema, Instant antesDe, Long antesId, String ip) {
		limiteDeLeitura.exigir(new Cota("mural:leitura:ip:" + ip, 300, Duration.ofMinutes(1)));
		var agora = agora();
		var cursor = antesDe != null && antesId != null;
		var linhas = jdbc.sql("""
				select c.id, c.tema, c.trecho, c.usuario_id, c.com_nome, c.publicado_em,
				  (select count(*) from mural_oracao o where o.clamor_id = c.id) as oracoes,
				  exists (select 1 from mural_oracao o where o.clamor_id = c.id and o.usuario_id = :viewer) as orei
				from mural_clamor c
				where c.status = 'PUBLICADO' and c.expira_em > :agora and (cast(:tema as varchar) is null or c.tema = :tema)
				  and (cast(:antesDe as timestamptz) is null or (c.publicado_em, c.id) < (cast(:antesDe as timestamptz), cast(:antesId as bigint)))
				order by c.publicado_em desc, c.id desc limit :limite""")
				.param("viewer", viewer == null ? -1L : viewer).param("agora", agora).param("tema", tema)
				.param("antesDe", cursor ? OffsetDateTime.ofInstant(antesDe, ZoneOffset.UTC) : null).param("antesId", cursor ? antesId : null)
				.param("limite", POR_PAGINA + 1)
				.query((rs, n) -> new LinhaPublica(rs.getLong("id"), rs.getString("tema"), rs.getString("trecho"), rs.getLong("usuario_id"),
						rs.getBoolean("com_nome"), rs.getObject("publicado_em", OffsetDateTime.class).toInstant(), rs.getLong("oracoes"),
						rs.getBoolean("orei")))
				.list();
		var temMais = linhas.size() > POR_PAGINA;
		if (temMais) linhas = linhas.subList(0, POR_PAGINA);
		var nomes = conta.resumos(linhas.stream().filter(LinhaPublica::comNome).map(LinhaPublica::usuario).distinct().toList());
		var itens = linhas.stream().map(l -> {
			var u = l.comNome() ? nomes.get(l.usuario()) : null;
			return new CartaoDoMural(l.id(), l.tema(), l.trecho(), u == null ? null : u.nomePublico(), l.publicadoEm(), l.oracoes(), l.orei(),
					viewer != null && viewer.equals(l.usuario()));
		}).toList();
		var hoje = agora.toInstant().atZone(TarefaRecorrente.FUSO).toLocalDate().atStartOfDay(TarefaRecorrente.FUSO).toOffsetDateTime();
		var oracoesHoje = jdbc.sql("select count(*) from mural_oracao where criado_em >= :hoje").param("hoje", hoje).query(Long.class).single();
		var total = jdbc.sql("""
				select count(*) from mural_clamor
				where status = 'PUBLICADO' and expira_em > :agora and (cast(:tema as varchar) is null or tema = :tema)""")
				.param("agora", agora).param("tema", tema).query(Long.class).single();
		return new PaginaDoMural(oracoesHoje, itens, total, temMais);
	}

	/** Uma por conta por clamor; repetir nao conta de novo. Clamor fora do ar: 404; o proprio: 409. */
	@Transactional
	public OracaoNoMural orar(long usuario, long clamor, Integer palavra) {
		exigir(new Cota("mural:orar:" + usuario, 30, Duration.ofMinutes(1)));
		if (palavra != null && (palavra < 0 || palavra >= PALAVRAS.size())) {
			throw new ErroDeNegocio(HttpStatus.BAD_REQUEST, "dados_invalidos", "Palavra invalida.", "Escolha uma das frases.");
		}
		var dono = jdbc.sql("select usuario_id from mural_clamor where id = :id and status = 'PUBLICADO' and expira_em > :agora")
				.param("id", clamor).param("agora", agora()).query(Long.class).optional()
				.orElseThrow(Mural::naoEncontrado);
		if (dono == usuario) throw new ErroDeNegocio(HttpStatus.CONFLICT, "mural_proprio", "Clamor proprio.", PROPRIO);
		jdbc.sql("insert into mural_oracao (clamor_id, usuario_id, palavra, criado_em) values (:c, :u, :p, :agora) on conflict do nothing")
				.param("c", clamor).param("u", usuario).param("p", palavra == null ? null : palavra.shortValue()).param("agora", agora()).update();
		return new OracaoNoMural(true, jdbc.sql("select count(*) from mural_oracao where clamor_id = :c").param("c", clamor).query(Long.class).single());
	}

	/** Volta a fila do admin (sai do ar na hora). O proprio autor revoga em vez de denunciar. */
	@Transactional
	public void denunciar(long usuario, long clamor) {
		exigir(new Cota("mural:denuncia:" + usuario, 10, Duration.ofHours(1)));
		var n = jdbc.sql("""
				update mural_clamor set status = 'PENDENTE', denunciado = true
				where id = :id and status = 'PUBLICADO' and usuario_id <> :u""").param("id", clamor).param("u", usuario).update();
		if (n == 0) throw naoEncontrado();
	}

	// --- autor ---

	/**
	 * Abre o clamor do pedido ao mural (fila do admin). So o dono, com a oracao pronta e sem risco na triagem. Um recusado pode
	 * ser reenviado (a linha velha sai); pendente ou no ar: 409.
	 */
	@Transactional
	public MeuClamor publicar(long usuario, UUID pedidoId, String trecho, boolean comNome, boolean consentimento) {
		exigir(new Cota("mural:publicar:" + usuario, 10, Duration.ofHours(1)));
		if (!consentimento) {
			throw new ErroDeNegocio(HttpStatus.BAD_REQUEST, "dados_invalidos", "Sem consentimento.", SEM_CONSENTIMENTO,
					List.of(new ErroDeCampo("consentimento", SEM_CONSENTIMENTO)));
		}
		var texto = validarTrecho(trecho);
		var p = pedidos.paraMural(pedidoId).filter(x -> x.dono() != null && x.dono() == usuario).orElseThrow(Mural::naoEncontrado);
		if (Boolean.TRUE.equals(p.risco())) throw new ErroDeNegocio(HttpStatus.CONFLICT, "mural_risco", "Pedido com risco.", RISCO);
		if (!COM_ORACAO.contains(p.status())) throw new ErroDeNegocio(HttpStatus.CONFLICT, "mural_cedo", "Sem oracao ainda.", CEDO);
		jdbc.sql("delete from mural_clamor where pedido_id = :p and status = 'RECUSADO'").param("p", pedidoId).update();
		var agora = agora();
		var id = jdbc.sql("""
				insert into mural_clamor (pedido_id, usuario_id, trecho, tema, com_nome, status, sinalizado, consentimento_versao, consentido_em, criado_em)
				values (:p, :u, :t, :tema, :nome, 'PENDENTE', :sinal, :versao, :agora, :agora)
				on conflict (pedido_id) do nothing returning id""")
				.param("p", pedidoId).param("u", usuario).param("t", texto).param("tema", p.tema()).param("nome", comNome)
				.param("sinal", p.risco() == null || sinalizado(texto)).param("versao", CONSENTIMENTO).param("agora", agora)
				.query(Long.class).optional()
				.orElseThrow(() -> new ErroDeNegocio(HttpStatus.CONFLICT, "mural_ja_enviado", "Ja no mural.", JA_ENVIADO));
		return new MeuClamor(id, pedidoId, "PENDENTE", texto, comNome, null, null, null, 0, Map.of());
	}

	/**
	 * Escolha da entrega: leva o clamor a fila do admin (PENDENTE) e marca o pedido, na mesma transacao. Com risco, texto
	 * purgado ou curto demais, so marca (nunca vai ao ar). O texto passa de 600? Corta com "…": o admin le e edita.
	 * {@code true} = foi para a fila.
	 */
	@Transactional
	boolean levar(me.clama.pedido.EscolhaDoMural e) {
		var texto = e.texto() == null ? "" : e.texto().strip().replace("\0", "");
		var vai = !e.risco() && texto.codePointCount(0, texto.length()) >= MINIMO;
		if (vai) {
			if (texto.codePointCount(0, texto.length()) > MAXIMO) texto = texto.substring(0, texto.offsetByCodePoints(0, MAXIMO - 1)) + "…";
			var agora = agora();
			jdbc.sql("""
					insert into mural_clamor (pedido_id, usuario_id, trecho, tema, com_nome, status, sinalizado, consentimento_versao, consentido_em, criado_em)
					values (:p, :u, :t, :tema, :nome, 'PENDENTE', :sinal, :versao, :consentido, :agora) on conflict (pedido_id) do nothing""")
					.param("p", e.id()).param("u", e.dono()).param("t", texto).param("tema", e.tema()).param("nome", e.comNome())
					.param("sinal", sinalizado(texto)).param("versao", CONSENTIMENTO)
					.param("consentido", OffsetDateTime.ofInstant(e.consentidoEm(), ZoneOffset.UTC)).param("agora", agora).update();
		}
		pedidos.marcarEnviadoAoMural(e.id());
		return vai;
	}

	@Transactional(readOnly = true)
	public List<MeuClamor> meus(long usuario) {
		var palavras = new LinkedHashMap<Long, Map<String, Long>>();
		jdbc.sql("""
				select o.clamor_id, o.palavra, count(*) as n from mural_oracao o join mural_clamor c on c.id = o.clamor_id
				where c.usuario_id = :u and o.palavra is not null group by o.clamor_id, o.palavra order by o.palavra""")
				.param("u", usuario)
				.query(rs -> {
					palavras.computeIfAbsent(rs.getLong(1), k -> new LinkedHashMap<>()).put(PALAVRAS.get(rs.getShort(2)), rs.getLong(3));
				});
		return jdbc.sql("""
				select c.id, c.pedido_id, c.status, c.trecho, c.com_nome, c.motivo_recusa, c.publicado_em, c.expira_em,
				  (select count(*) from mural_oracao o where o.clamor_id = c.id) as oracoes
				from mural_clamor c where c.usuario_id = :u order by c.criado_em desc""")
				.param("u", usuario)
				.query((rs, n) -> new MeuClamor(rs.getLong("id"), rs.getObject("pedido_id", UUID.class), rs.getString("status"),
						rs.getString("trecho"), rs.getBoolean("com_nome"), rs.getString("motivo_recusa"), instante(rs.getObject("publicado_em", OffsetDateTime.class)),
						instante(rs.getObject("expira_em", OffsetDateTime.class)), rs.getLong("oracoes"),
						palavras.getOrDefault(rs.getLong("id"), Map.of())))
				.list();
	}

	/** Revogar apaga na hora (com as oracoes recebidas): o consentimento foi retirado. */
	@Transactional
	public void revogar(long usuario, long clamor) {
		var n = jdbc.sql("delete from mural_clamor where id = :id and usuario_id = :u").param("id", clamor).param("u", usuario).update();
		if (n == 0) throw naoEncontrado();
	}

	// --- admin ---

	/** Fila: denunciados e sinalizados primeiro, depois os mais antigos. Outros status: mais novos primeiro. */
	@Transactional(readOnly = true)
	public List<ClamorParaAdmin> fila(String status) {
		var pendente = "PENDENTE".equals(status);
		var linhas = jdbc.sql("select id, tema, trecho, com_nome, usuario_id, sinalizado, denunciado, status, motivo_recusa, criado_em, publicado_em"
				+ " from mural_clamor where status = :s order by "
				+ (pendente ? "denunciado desc, sinalizado desc, criado_em asc" : "coalesce(publicado_em, criado_em) desc") + " limit 200")
				.param("s", status)
				.query((rs, n) -> new LinhaDeAdmin(rs.getLong("id"), rs.getString("tema"), rs.getString("trecho"), rs.getBoolean("com_nome"),
						rs.getLong("usuario_id"), rs.getBoolean("sinalizado"), rs.getBoolean("denunciado"), rs.getString("status"),
						rs.getString("motivo_recusa"), instante(rs.getObject("criado_em", OffsetDateTime.class)),
						instante(rs.getObject("publicado_em", OffsetDateTime.class))))
				.list();
		var nomes = conta.resumos(linhas.stream().map(LinhaDeAdmin::usuario).distinct().toList());
		return linhas.stream().map(l -> {
			var u = nomes.get(l.usuario());
			return new ClamorParaAdmin(l.id(), l.tema(), l.trecho(), l.comNome(), u == null ? null : u.nomePublico(), l.sinalizado(),
					l.denunciado(), l.status(), l.motivoRecusa(), l.criadoEm(), l.publicadoEm());
		}).toList();
	}

	/** Publica (com o trecho editado, se veio). Reaprovar depois de denuncia mantem a data de saida do ar. */
	@Transactional
	public void aprovar(long admin, long clamor, String trechoEditado) {
		var texto = trechoEditado == null ? null : validarTrecho(trechoEditado);
		var agora = agora();
		var n = jdbc.sql("""
				update mural_clamor set status = 'PUBLICADO', trecho = coalesce(:t, trecho), denunciado = false, motivo_recusa = null,
				  sinalizado = case when cast(:t as text) is null then sinalizado else :sinal end,
				  publicado_em = coalesce(publicado_em, :agora), expira_em = coalesce(expira_em, :expira)
				where id = :id and status = 'PENDENTE'""")
				.param("t", texto).param("sinal", texto != null && sinalizado(texto)).param("agora", agora)
				.param("expira", agora.plus(NO_AR)).param("id", clamor).update();
		if (n == 0) throw naoEncontrado();
		auditoria.registrar(admin, "mural_clamor", String.valueOf(clamor), Acao.MUDANCA, Map.of("status", "PUBLICADO", "editado", texto != null));
	}

	/** RecusaNoMural com motivo (o autor le na jornada). Vale para pendente ou no ar. */
	@Transactional
	public void recusar(long admin, long clamor, String motivo) {
		var m = motivo == null ? "" : motivo.strip();
		if (m.length() < 3 || m.length() > 300) {
			var msg = "Escreva o motivo (de 3 a 300 caracteres): a pessoa vai ler.";
			throw new ErroDeNegocio(HttpStatus.BAD_REQUEST, "dados_invalidos", "Motivo invalido.", msg, List.of(new ErroDeCampo("motivo", msg)));
		}
		var n = jdbc.sql("update mural_clamor set status = 'RECUSADO', motivo_recusa = :m where id = :id and status in ('PENDENTE', 'PUBLICADO')")
				.param("m", m).param("id", clamor).update();
		if (n == 0) throw naoEncontrado();
		auditoria.registrar(admin, "mural_clamor", String.valueOf(clamor), Acao.MUDANCA, Map.of("status", "RECUSADO"));
	}

	// ---

	static String validarTrecho(String trecho) {
		var t = trecho == null ? "" : trecho.strip();
		var tamanho = t.codePointCount(0, t.length());
		if (tamanho > MAXIMO) throw campo("trecho", TRECHO_LONGO);
		if (tamanho < MINIMO || t.indexOf('\0') >= 0) throw campo("trecho", TRECHO_CURTO);
		return t;
	}

	static boolean sinalizado(String texto) {
		return DADO_PESSOAL.matcher(texto).find();
	}

	private void exigir(Cota cota) {
		try {
			limite.exigir(cota);
		} catch (ErroDeNegocio e) {
			throw new ErroDeNegocio(HttpStatus.TOO_MANY_REQUESTS, LimiteDeTaxa.CODIGO, e.getMessage(), CALMA);
		}
	}

	private OffsetDateTime agora() {
		return OffsetDateTime.ofInstant(relogio.instant().truncatedTo(ChronoUnit.MICROS), ZoneOffset.UTC);
	}

	private static Instant instante(OffsetDateTime t) {
		return t == null ? null : t.toInstant();
	}

	private static ErroDeNegocio campo(String campo, String msg) {
		return new ErroDeNegocio(HttpStatus.BAD_REQUEST, "dados_invalidos", "Dados inválidos.", msg, List.of(new ErroDeCampo(campo, msg)));
	}

	private static ErroDeNegocio naoEncontrado() {
		return new ErroDeNegocio(HttpStatus.NOT_FOUND, "mural_nao_encontrado", "Clamor nao encontrado.", NAO_ENCONTRADO);
	}
}
