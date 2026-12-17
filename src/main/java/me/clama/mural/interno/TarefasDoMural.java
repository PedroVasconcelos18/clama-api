package me.clama.mural.interno;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import me.clama.infra.alerta.AlertaAoAdmin;
import me.clama.infra.email.EnviadorDeEmail;
import me.clama.infra.email.ModelosDeEmail;
import me.clama.infra.fila.TarefaRecorrente;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** As duas tarefas do mural: o resumo da fila ao admin e a purga dos 30 dias. */
class TarefasDoMural {

	private static final Logger LOG = LoggerFactory.getLogger(TarefasDoMural.class);

	private TarefasDoMural() {}

	/**
	 * {@code alerta-mural}, as 08:05: quantos clamores esperam moderacao. Sem o texto (alerta sem PII): o admin le no
	 * admin. Fila vazia nao envia; a chave do dia deixa a Resend descartar um segundo envio.
	 */
	@Component
	static class Alerta extends TarefaRecorrente {

		private final JdbcClient jdbc;
		private final ModelosDeEmail modelos;
		private final EnviadorDeEmail enviador;
		private final AlertaAoAdmin.Props props;
		private final Clock relogio;

		Alerta(JdbcClient jdbc, ModelosDeEmail modelos, EnviadorDeEmail enviador, AlertaAoAdmin.Props props, Clock relogio) {
			super("alerta-mural", "0 5 8 * * *");
			this.jdbc = jdbc;
			this.modelos = modelos;
			this.enviador = enviador;
			this.props = props;
			this.relogio = relogio;
		}

		@Override
		protected String executar(boolean dryRun) {
			var c = jdbc.sql("""
					select count(*) as total, count(*) filter (where sinalizado) as sinalizados, count(*) filter (where denunciado) as denunciados
					from mural_clamor where status = 'PENDENTE'""")
					.query((rs, n) -> new long[] { rs.getLong(1), rs.getLong(2), rs.getLong(3) }).single();
			if (c[0] == 0) return "fila do mural vazia, nada enviado";
			var resumo = "Mural: " + c[0] + " clamor(es) aguardando moderação (" + c[1] + " sinalizado(s), " + c[2] + " denunciado(s))";
			if (dryRun) return resumo + ", nada enviado (simulação)";
			var link = props.frontendUrl().replaceAll("/+$", "") + "/admin/mural";
			enviador.enviar(modelos.montar(props.emailAdmin(), resumo, "alerta_mural", Map.of("resumo", resumo, "link", link)),
					"alerta-mural/" + relogio.instant().atZone(FUSO).toLocalDate());
			LOG.info("alerta-mural: enviado ({} pendente(s))", c[0]);
			return "resumo enviado: " + resumo;
		}
	}

	/**
	 * {@code levar-ao-mural}, a cada 5 minutos: quem escolheu o mural na entrega entra na fila do admin assim que a oracao
	 * fica pronta e a triagem de crise termina sem risco. Um pedido por transacao: um erro nao segura os outros.
	 */
	@Component
	static class Levar extends TarefaRecorrente {

		private final me.clama.pedido.PedidoApi pedidos;
		private final Mural mural;

		Levar(me.clama.pedido.PedidoApi pedidos, Mural mural) {
			super("levar-ao-mural", "0 */5 * * * *");
			this.pedidos = pedidos;
			this.mural = mural;
		}

		@Override
		protected String executar(boolean dryRun) {
			var prontos = pedidos.escolhasProntasParaOMural(100);
			if (dryRun) return prontos.size() + " pedido(s) prontos para o mural (simulação)";
			int fila = 0, falhas = 0;
			for (var e : prontos) {
				try {
					if (mural.levar(e)) fila++;
				} catch (RuntimeException ex) {
					falhas++;
					LOG.warn("levar-ao-mural: falhou (pedido_id={}, erro={})", e.id(), ex.getClass().getSimpleName());
				}
			}
			var resumo = fila + " clamor(es) na fila do mural, " + (prontos.size() - fila - falhas) + " descartado(s)";
			if (falhas > 0) throw new FalhaParcial(resumo + ", " + falhas + " falha(s)");
			return resumo;
		}
	}

	/**
	 * {@code purgar-mural}, as 03:20: no ar ha mais de 30 dias, ou parado (pendente, recusado) criado ha mais de 30 dias, sai
	 * do banco com as oracoes (CASCADE). A pessoa pode abrir de novo pela jornada enquanto o pedido existir.
	 */
	@Component
	static class Purga extends TarefaRecorrente {

		private final JdbcClient jdbc;
		private final Clock relogio;

		Purga(JdbcClient jdbc, Clock relogio) {
			super("purgar-mural", "0 20 3 * * *");
			this.jdbc = jdbc;
			this.relogio = relogio;
		}

		@Override
		protected String executar(boolean dryRun) {
			var agora = OffsetDateTime.ofInstant(relogio.instant(), ZoneOffset.UTC);
			var onde = " from mural_clamor where (status = 'PUBLICADO' and expira_em <= :agora) or (status <> 'PUBLICADO' and criado_em <= :corte)";
			if (dryRun) {
				var n = jdbc.sql("select count(*)" + onde).param("agora", agora).param("corte", agora.minus(Mural.NO_AR)).query(Long.class).single();
				return n + " clamor(es) sairiam do mural (simulação)";
			}
			var n = jdbc.sql("delete" + onde).param("agora", agora).param("corte", agora.minus(Mural.NO_AR)).update();
			LOG.info("purgar-mural: {} clamor(es) apagados", n);
			return n + " clamor(es) apagados";
		}
	}
}
