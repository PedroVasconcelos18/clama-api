package me.clama.mural.interno;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.boot.test.context.SpringBootTest.WebEnvironment.RANDOM_PORT;

import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import me.clama.BancoDeTeste;
import me.clama.conta.interno.Papel;
import me.clama.conta.interno.UsuarioRepository;
import me.clama.conta.web.Navegador;
import me.clama.infra.cripto.HmacDeIdentificador;
import me.clama.infra.seguranca.LimiteDeTaxa;
import me.clama.pedido.interno.Pedido;
import me.clama.pedido.interno.PedidoRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;

@SpringBootTest(webEnvironment = RANDOM_PORT)
@Import(BancoDeTeste.class)
class MuralTest {

	@LocalServerPort int porta;
	@Autowired JdbcTemplate jdbc;
	@Autowired UsuarioRepository usuarios;
	@Autowired PasswordEncoder encoder;
	@Autowired LimiteDeTaxa limite;
	@Autowired PedidoRepository pedidos;
	@Autowired HmacDeIdentificador hmac;
	@Autowired Clock relogio;
	@Autowired TarefasDoMural.Purga purga;
	@Autowired TarefasDoMural.Levar levar;
	@Autowired org.springframework.jdbc.core.simple.JdbcClient jdbcClient;
	@Autowired me.clama.infra.email.ModelosDeEmail modelos;
	@Autowired me.clama.infra.alerta.AlertaAoAdmin.Props props;

	record Logado(Navegador nav, Long id) {}

	@BeforeEach
	@AfterEach
	void limpar() {
		limite.limpar();
		jdbc.update("delete from mural_clamor");
		jdbc.update("delete from pedido");
		jdbc.update("delete from usuario where email like 'mur-%'");
		jdbc.update("delete from plano where nome like 'Mural-%'");
		jdbc.update(me.clama.BancoDeTeste.LIMPAR_FILA);
		jdbc.update("""
				insert into plano (nome, descricao, valor_centavos, complexidade, tipo, ordem)
				values ('Gratuito', 'Sua primeira oração', 0, 'SIMPLES', 'GRATUITO', 1000)
				on conflict (tipo) where tipo <> 'COMUM' do nothing""");
	}

	// --- escolha na entrega ---

	java.net.http.HttpResponse<String> pedirGratuito(Logado u, String mural, Boolean consentimento) throws Exception {
		var corpo = new java.util.LinkedHashMap<String, Object>(Map.of("nome", "Maria Teste", "email", "maria@exemplo.com",
				"cpfCnpj", "529.982.247-25", "pedidoOracao", "Pela saúde da minha mãe, que opera semana que vem.", "consentAceito", true,
				"tema", "saude", "mural", mural));
		if (consentimento != null) corpo.put("muralConsentimento", consentimento);
		return u.nav().post("/api/pedidos/gratuito", json(corpo));
	}

	@Test
	void entregaNoMuralSemConsentimentoE400() throws Exception {
		var u = logado(Papel.CLIENTE);
		var res = pedirGratuito(u, "ANONIMO", null);
		assertThat(res.statusCode()).as(res.body()).isEqualTo(400);
		assertThat(res.body()).contains("muralConsentimento");
		assertThat(jdbc.queryForObject("select count(*) from pedido", Long.class)).isZero();
	}

	@Test
	void entregaComNomeVaiAFilaQuandoAOracaoFicaPronta() throws Exception {
		var u = logado(Papel.CLIENTE);
		var res = pedirGratuito(u, "COM_NOME", true);
		assertThat(res.statusCode()).as(res.body()).isEqualTo(201);
		var id = UUID.fromString(json(res).get("id").asString());

		assertThat(levar.executar(false)).startsWith("0 clamor"); // sem oracao nem triagem ainda
		jdbc.update("update pedido set status = 'ENVIADA', risco = false where id = ?", id);
		assertThat(levar.executar(false)).startsWith("1 clamor(es) na fila");

		var linha = jdbc.queryForMap("select status, trecho, tema, com_nome, usuario_id, consentimento_versao from mural_clamor where pedido_id = ?", id);
		assertThat(linha).containsEntry("status", "PENDENTE").containsEntry("tema", "saude").containsEntry("com_nome", true)
				.containsEntry("usuario_id", u.id()).containsEntry("consentimento_versao", Mural.CONSENTIMENTO);
		assertThat((String) linha.get("trecho")).isEqualTo("Pela saúde da minha mãe, que opera semana que vem.");

		// uma vez so: revogado, nao volta
		autorRevoga(u, id);
		assertThat(levar.executar(false)).startsWith("0 clamor");
		assertThat(jdbc.queryForObject("select count(*) from mural_clamor", Long.class)).isZero();
	}

	@Test
	void entregaComRiscoNaTriagemNuncaVaiAFila() throws Exception {
		var u = logado(Papel.CLIENTE);
		var id = UUID.fromString(json(pedirGratuito(u, "ANONIMO", true)).get("id").asString());
		jdbc.update("update pedido set status = 'ENVIADA', risco = true where id = ?", id);
		assertThat(levar.executar(false)).isEqualTo("0 clamor(es) na fila do mural, 1 descartado(s)");
		assertThat(jdbc.queryForObject("select count(*) from mural_clamor", Long.class)).isZero();
		assertThat(jdbc.queryForObject("select mural_enviado_em is not null from pedido where id = ?", Boolean.class, id)).isTrue();
	}

	@Test
	void soEuNaoGuardaEscolha() throws Exception {
		var u = logado(Papel.CLIENTE);
		var id = UUID.fromString(json(pedirGratuito(u, "SO_EU", null)).get("id").asString());
		jdbc.update("update pedido set status = 'ENVIADA', risco = false where id = ?", id);
		assertThat(levar.executar(false)).isEqualTo("0 clamor(es) na fila do mural, 0 descartado(s)");
		assertThat(jdbc.queryForObject("select mural_visibilidade from pedido where id = ?", String.class, id)).isNull();
	}

	void autorRevoga(Logado u, UUID pedido) throws Exception {
		var id = jdbc.queryForObject("select id from mural_clamor where pedido_id = ?", Long.class, pedido);
		assertThat(u.nav().delete("/api/mural/meus/" + id).statusCode()).isEqualTo(204);
	}

	@Test
	void fluxoCompleto_publicarModerarOrarEAutorVeAsPalavras() throws Exception {
		var autor = logado(Papel.CLIENTE);
		var pedido = pedido(autor.id(), "ENVIADA", false);

		var pub = autor.nav().post("/api/mural/meus", json(Map.of("pedidoId", pedido, "trecho", "Peço oração pela saúde da minha mãe.",
				"comNome", false, "consentimento", true)));
		assertThat(pub.statusCode()).as(pub.body()).isEqualTo(201);
		assertThat(json(pub).get("status").asString()).isEqualTo("PENDENTE");
		assertThat(itens(anonimo().get("/api/mural"))).isZero(); // pendente nao aparece

		var admin = logado(Papel.ADMIN);
		var fila = json(admin.nav().get("/api/admin/mural"));
		assertThat(fila.size()).isEqualTo(1);
		var id = fila.get(0).get("id").asLong();
		assertThat(admin.nav().post("/api/admin/mural/" + id + "/aprovar", json(Map.of("trecho", "Peço oração pela saúde da minha mãe, por favor.")))
				.statusCode()).isEqualTo(204);

		var lista = json(anonimo().get("/api/mural"));
		assertThat(lista.get("itens").size()).isEqualTo(1);
		var cartao = lista.get("itens").get(0);
		assertThat(cartao.get("trecho").asString()).endsWith("por favor."); // o trecho editado pelo admin
		assertThat(cartao.get("autor").isNull()).isTrue(); // sem nome
		assertThat(cartao.has("usuarioId") || cartao.has("pedidoId")).isFalse();
		assertThat(cartao.get("tema").asString()).isEqualTo("familia");

		var quemOra = logado(Papel.CLIENTE);
		var orou = quemOra.nav().post("/api/mural/" + id + "/oracoes", json(Map.of("palavra", 2)));
		assertThat(orou.statusCode()).as(orou.body()).isEqualTo(200);
		assertThat(json(orou).get("oracoes").asLong()).isEqualTo(1);
		assertThat(json(quemOra.nav().post("/api/mural/" + id + "/oracoes", "{}")).get("oracoes").asLong()).isEqualTo(1); // uma por conta
		var visto = json(quemOra.nav().get("/api/mural")).get("itens").get(0);
		assertThat(visto.get("orei").asBoolean()).isTrue();
		assertThat(json(quemOra.nav().get("/api/mural")).get("oracoesHoje").asLong()).isEqualTo(1);

		assertThat(autor.nav().post("/api/mural/" + id + "/oracoes", "{}").statusCode()).isEqualTo(409); // o proprio

		var meus = json(autor.nav().get("/api/mural/meus"));
		assertThat(meus.get(0).get("status").asString()).isEqualTo("PUBLICADO");
		assertThat(meus.get(0).get("oracoes").asLong()).isEqualTo(1);
		assertThat(meus.get(0).get("palavras").get("Você não está só").asLong()).isEqualTo(1);
		assertThat(meus.get(0).toString()).doesNotContain(String.valueOf(quemOra.id()) + ",").doesNotContain("mur-");
	}

	@Test
	void comNomeMostraONomePublico() throws Exception {
		var autor = logado(Papel.CLIENTE);
		publicarEAprovar(autor, pedido(autor.id(), "ENVIADA", false), true);
		assertThat(json(anonimo().get("/api/mural")).get("itens").get(0).get("autor").asString()).isEqualTo("Maria T.");
	}

	@Test
	void anonimoNaoOraNemPublica() throws Exception {
		var autor = logado(Papel.CLIENTE);
		var id = publicarEAprovar(autor, pedido(autor.id(), "ENVIADA", false), false);
		assertThat(anonimo().post("/api/mural/" + id + "/oracoes", "{}").statusCode()).isEqualTo(401);
		assertThat(anonimo().get("/api/mural/meus").statusCode()).isEqualTo(401);
		assertThat(anonimo().get("/api/admin/mural").statusCode()).isEqualTo(401);
		assertThat(autor.nav().get("/api/admin/mural").statusCode()).isEqualTo(403);
	}

	@Test
	void semConsentimentoNaoPublica() throws Exception {
		var autor = logado(Papel.CLIENTE);
		var res = autor.nav().post("/api/mural/meus", json(Map.of("pedidoId", pedido(autor.id(), "ENVIADA", false),
				"trecho", "Um clamor qualquer aqui.", "comNome", false, "consentimento", false)));
		assertThat(res.statusCode()).isEqualTo(400);
		assertThat(jdbc.queryForObject("select count(*) from mural_clamor", Long.class)).isZero();
	}

	@Test
	void pedidoComRiscoNuncaVaiAoMural() throws Exception {
		var autor = logado(Papel.CLIENTE);
		var res = publicar(autor, pedido(autor.id(), "ENVIADA", true), false);
		assertThat(res.statusCode()).isEqualTo(409);
		assertThat(json(res).get("codigo").asString()).isEqualTo("mural_risco");
	}

	@Test
	void pedidoSemOracaoEspera() throws Exception {
		var autor = logado(Papel.CLIENTE);
		assertThat(json(publicar(autor, pedido(autor.id(), "AGUARDANDO_PAGAMENTO", false), false)).get("codigo").asString()).isEqualTo("mural_cedo");
	}

	/** Pedido de antes da triagem (ou triagem que falhou): vai a fila, sinalizado, em vez de "tente de novo" para sempre. */
	@Test
	void pedidoSemTriagemVaiAFilaSinalizado() throws Exception {
		var autor = logado(Papel.CLIENTE);
		var res = publicar(autor, pedido(autor.id(), "ENVIADA", null), false);
		assertThat(res.statusCode()).as(res.body()).isEqualTo(201);
		assertThat(jdbc.queryForObject("select sinalizado from mural_clamor", Boolean.class)).isTrue();
	}

	@Test
	void alertaDoMuralSaiNaHoraQuandoChegaClamorEAsOitoComOResumo() throws Exception {
		var autor = logado(Papel.CLIENTE);
		var chegou = Instant.parse("2026-12-18T12:25:00Z"); // 09:25 em Sao Paulo
		jdbc.update("""
				insert into mural_clamor (pedido_id, usuario_id, trecho, tema, com_nome, status, sinalizado, consentimento_versao, consentido_em, criado_em)
				values (?, ?, 'Pela minha família, por favor', 'familia', false, 'PENDENTE', false, 'mural-1', ?, ?)""",
				pedido(autor.id(), "ENVIADA", false), autor.id(), java.sql.Timestamp.from(chegou), java.sql.Timestamp.from(chegou));
		var caixa = new me.clama.CaixaDeSaidaEmMemoria();
		java.util.function.Function<String, String> rodarAs = iso -> new TarefasDoMural.Alerta(jdbcClient, modelos, caixa, props,
				Clock.fixed(Instant.parse(iso), java.time.ZoneOffset.UTC)).executar(false);

		assertThat(rodarAs.apply("2026-12-18T13:05:00Z")).startsWith("resumo enviado: Mural: 1 clamor"); // 10:05, chegou ha 40 min
		assertThat(caixa.enviados()).singleElement().satisfies(e -> {
			assertThat(e.email().para()).isEqualTo(props.emailAdmin());
			assertThat(e.chave()).isEqualTo("alerta-mural/2026-12-18T10:00");
		});
		assertThat(rodarAs.apply("2026-12-18T14:05:00Z")).isEqualTo("nada novo na fila do mural, nada enviado"); // 11:05
		assertThat(rodarAs.apply("2026-12-19T11:05:00Z")).startsWith("resumo enviado"); // 08:05 do dia seguinte
		assertThat(caixa.enviados()).hasSize(2);
	}

	@Test
	void muralVemDe12Em12PeloCursorComTotal() throws Exception {
		var autor = logado(Papel.CLIENTE);
		var agora = relogio.instant();
		for (int i = 0; i < 14; i++) {
			var em = java.sql.Timestamp.from(agora.minusSeconds(60L * (i + 1)));
			jdbc.update("""
					insert into mural_clamor (pedido_id, usuario_id, trecho, tema, com_nome, status, sinalizado, consentimento_versao,
					  consentido_em, criado_em, publicado_em, expira_em)
					values (?, ?, ?, 'familia', false, 'PUBLICADO', false, 'mural-1', ?, ?, ?, ?)""",
					pedido(autor.id(), "ENVIADA", false), autor.id(), "Clamor numero " + i + " pela familia", em, em, em,
					java.sql.Timestamp.from(agora.plus(java.time.Duration.ofDays(10))));
		}
		var p1 = json(anonimo().get("/api/mural"));
		assertThat(p1.get("itens").size()).isEqualTo(12);
		assertThat(p1.get("total").asLong()).isEqualTo(14);
		assertThat(p1.get("temMais").asBoolean()).isTrue();
		var ultimo = p1.get("itens").get(11);
		var p2 = json(anonimo().get("/api/mural?antesDe=" + ultimo.get("publicadoEm").asString() + "&antesId=" + ultimo.get("id").asLong()));
		assertThat(p2.get("itens").size()).isEqualTo(2);
		assertThat(p2.get("temMais").asBoolean()).isFalse();
		assertThat(p2.get("itens").get(1).get("trecho").asString()).isEqualTo("Clamor numero 13 pela familia");
		assertThat(json(anonimo().get("/api/mural?tema=luto")).get("total").asLong()).isZero();
	}

	@Test
	void pedidoDeOutraPessoaE404() throws Exception {
		var dono = logado(Papel.CLIENTE);
		var outro = logado(Papel.CLIENTE);
		assertThat(publicar(outro, pedido(dono.id(), "ENVIADA", false), false).statusCode()).isEqualTo(404);
	}

	@Test
	void numeroDeTelefoneSobeSinalizado() throws Exception {
		var autor = logado(Papel.CLIENTE);
		var res = autor.nav().post("/api/mural/meus", json(Map.of("pedidoId", pedido(autor.id(), "ENVIADA", false),
				"trecho", "Me liguem no (11) 99999-0000 por favor", "comNome", false, "consentimento", true)));
		assertThat(res.statusCode()).isEqualTo(201);
		assertThat(jdbc.queryForObject("select sinalizado from mural_clamor", Boolean.class)).isTrue();
	}

	@Test
	void denunciaTiraDoArEVoltaAFila() throws Exception {
		var autor = logado(Papel.CLIENTE);
		var id = publicarEAprovar(autor, pedido(autor.id(), "ENVIADA", false), false);
		var outro = logado(Papel.CLIENTE);
		assertThat(outro.nav().post("/api/mural/" + id + "/denuncia", "{}").statusCode()).isEqualTo(204);
		assertThat(itens(anonimo().get("/api/mural"))).isZero();
		var fila = json(logado(Papel.ADMIN).nav().get("/api/admin/mural"));
		assertThat(fila.get(0).get("denunciado").asBoolean()).isTrue();
	}

	@Test
	void recusaComMotivoEReenvio() throws Exception {
		var autor = logado(Papel.CLIENTE);
		var pedido = pedido(autor.id(), "ENVIADA", false);
		publicar(autor, pedido, false);
		var admin = logado(Papel.ADMIN);
		var id = json(admin.nav().get("/api/admin/mural")).get(0).get("id").asLong();
		assertThat(admin.nav().post("/api/admin/mural/" + id + "/recusar", json(Map.of("motivo", "x"))).statusCode()).isEqualTo(400);
		assertThat(admin.nav().post("/api/admin/mural/" + id + "/recusar", json(Map.of("motivo", "Tem o nome de outra pessoa."))).statusCode()).isEqualTo(204);
		var meus = json(autor.nav().get("/api/mural/meus"));
		assertThat(meus.get(0).get("status").asString()).isEqualTo("RECUSADO");
		assertThat(meus.get(0).get("motivoRecusa").asString()).isEqualTo("Tem o nome de outra pessoa.");
		assertThat(publicar(autor, pedido, false).statusCode()).isEqualTo(201); // reenvio troca a recusa
		assertThat(publicar(autor, pedido, false).statusCode()).isEqualTo(409); // ja na fila
	}

	@Test
	void revogarTiraDoArNaHora() throws Exception {
		var autor = logado(Papel.CLIENTE);
		var id = publicarEAprovar(autor, pedido(autor.id(), "ENVIADA", false), false);
		assertThat(logado(Papel.CLIENTE).nav().delete("/api/mural/meus/" + id).statusCode()).isEqualTo(404); // so o autor
		assertThat(autor.nav().delete("/api/mural/meus/" + id).statusCode()).isEqualTo(204);
		assertThat(itens(anonimo().get("/api/mural"))).isZero();
		assertThat(jdbc.queryForObject("select count(*) from mural_clamor", Long.class)).isZero();
	}

	@Test
	void purgaApagaDepoisDe30Dias() throws Exception {
		var autor = logado(Papel.CLIENTE);
		var id = publicarEAprovar(autor, pedido(autor.id(), "ENVIADA", false), false);
		assertThat(purga.executar(false)).isEqualTo("0 clamor(es) apagados");
		jdbc.update("update mural_clamor set expira_em = now() - interval '1 minute' where id = ?", id);
		assertThat(itens(anonimo().get("/api/mural"))).isZero(); // expirado nem aparece
		assertThat(purga.executar(false)).isEqualTo("1 clamor(es) apagados");
	}

	@Test
	void exclusaoDaContaLevaOClamor() throws Exception {
		var autor = logado(Papel.CLIENTE);
		publicarEAprovar(autor, pedido(autor.id(), "ENVIADA", false), false);
		jdbc.update("delete from pedido");
		jdbc.update("delete from usuario where id = ?", autor.id());
		assertThat(jdbc.queryForObject("select count(*) from mural_clamor", Long.class)).isZero();
	}

	// ---

	long publicarEAprovar(Logado autor, UUID pedido, boolean comNome) throws Exception {
		assertThat(publicar(autor, pedido, comNome).statusCode()).isEqualTo(201);
		var id = jdbc.queryForObject("select id from mural_clamor where pedido_id = ?", Long.class, pedido);
		assertThat(logado(Papel.ADMIN).nav().post("/api/admin/mural/" + id + "/aprovar", "{}").statusCode()).isEqualTo(204);
		return id;
	}

	java.net.http.HttpResponse<String> publicar(Logado autor, UUID pedido, boolean comNome) throws Exception {
		return autor.nav().post("/api/mural/meus", json(Map.of("pedidoId", pedido, "trecho", "Peço oração pela minha família.",
				"comNome", comNome, "consentimento", true)));
	}

	UUID pedido(Long dono, String status, Boolean risco) {
		var agora = relogio.instant();
		var plano = jdbc.queryForObject("insert into plano (nome, valor_centavos, complexidade, tipo, ordem) values (?, 0, 'SIMPLES', 'COMUM', 1) returning id", Long.class, "Mural-" + UUID.randomUUID());
		var d = new Pedido.Dados(dono, plano, null, 0, "Maria Teste", "maria@exemplo.com", null, null, null, null,
				"Pela família", agora, null, "1", "familia");
		var p = pedidos.saveAndFlush(Pedido.novo(d, hmac, agora));
		jdbc.update("update pedido set status = ?, risco = ? where id = ?", status, risco, p.getId());
		return p.getId();
	}

	Logado logado(Papel papel) throws Exception {
		var email = "mur-" + UUID.randomUUID() + "@exemplo.com";
		var u = Navegador.usuario(usuarios, encoder, email, "senha-forte-123", papel);
		u.renomear("Maria Teste");
		usuarios.saveAndFlush(u);
		var nav = new Navegador(porta);
		var res = nav.login(email, "senha-forte-123");
		if (res.statusCode() != 200) throw new IllegalStateException("login falhou: " + res.body());
		return new Logado(nav, u.getId());
	}

	Navegador anonimo() throws Exception {
		var nav = new Navegador(porta);
		nav.get("/api/auth/eu");
		return nav;
	}

	static int itens(java.net.http.HttpResponse<String> res) {
		return json(res).get("itens").size();
	}

	static String json(Object o) {
		return Navegador.JSON.writeValueAsString(o);
	}

	static tools.jackson.databind.JsonNode json(java.net.http.HttpResponse<String> res) {
		return Navegador.json(res);
	}
}
