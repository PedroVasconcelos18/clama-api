package me.clama.pedido.interno;

import jakarta.persistence.LockModeType;
import jakarta.persistence.QueryHint;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.QueryHints;
import org.springframework.transaction.annotation.Transactional;

public interface PedidoRepository extends JpaRepository<Pedido, UUID>, org.springframework.data.jpa.repository.JpaSpecificationExecutor<Pedido> {

	/** {@code SELECT ... FOR UPDATE} com espera maxima de 15 s (lock preso vira erro, nao fila eterna). */
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@QueryHints(@QueryHint(name = "jakarta.persistence.lock.timeout", value = "15000"))
	@Query("select p from Pedido p where p.id = :id")
	Optional<Pedido> travar(UUID id);

	/** Limite de um gratuito por dia: so conta o gratuito da conta, nao o pago nem o freemium (sem usuario). */
	boolean existsByUsuarioIdAndGratuitoTrueAndCriadoEmAfter(Long usuarioId, Instant desde);

	/** O que o status publico le: sem PII, sem hidratar o {@code Pedido} (a oracao cifrada so sai por {@link #oracaoDe}). */
	record Status(UUID id, me.clama.pedido.StatusPedido status, Long planoId, Long instituicaoId, long valorCentavos,
			Instant criadoEm, String ultimoErro) {}

	@Query("select new me.clama.pedido.interno.PedidoRepository$Status(p.id, p.status, p.planoId, p.instituicaoId, p.valorCentavos, p.criadoEm, p.ultimoErro) from Pedido p where p.id = :id")
	Optional<Status> status(UUID id);

	/** Escolheram o mural na entrega, oracao pronta, triados, com dono e ainda nao levados: os mais antigos primeiro. */
	@Query("""
			select p from Pedido p where p.muralVisibilidade in ('ANONIMO', 'COM_NOME') and p.muralEnviadoEm is null
			and p.status in (me.clama.pedido.StatusPedido.ORACAO_GERADA, me.clama.pedido.StatusPedido.ENVIADA)
			and p.risco is not null and p.usuarioId is not null order by p.criadoEm""")
	List<Pedido> prontosParaOMural(org.springframework.data.domain.Pageable pagina);

	/** Decifra so a oracao. */
	@Query("select p.oracao from Pedido p where p.id = :id")
	Optional<String> oracaoDe(UUID id);

	@Query("select new me.clama.pedido.PedidoResumo(p.id, p.status, p.planoId, p.instituicaoId, p.valorCentavos, p.gratuito, p.criadoEm, p.atualizadoEm, p.ultimoErro) from Pedido p where p.id in :ids")
	List<me.clama.pedido.PedidoResumo> resumos(java.util.Collection<UUID> ids);

	/** Decifra so nome e e-mail (o {@code CampoCifrado} age na leitura do atributo, sem hidratar CPF nem oracao). */
	record NomeEEmail(UUID id, String nome, String email) {
		@Override
		public String toString() {
			return "NomeEEmail[...]";
		}
	}

	/** So o nome (a previa e o CSV da instituicao nao precisam do e-mail, entao ele nem e decifrado). */
	record Nome(UUID id, String nome) {
		@Override
		public String toString() {
			return "Nome[...]";
		}
	}

	@Query("select new me.clama.pedido.interno.PedidoRepository$Nome(p.id, p.nome) from Pedido p where p.id in :ids")
	List<Nome> nomes(java.util.Collection<UUID> ids);

	@Query("select new me.clama.pedido.interno.PedidoRepository$NomeEEmail(p.id, p.nome, p.email) from Pedido p where p.id in :ids")
	List<NomeEEmail> doadores(java.util.Collection<UUID> ids);

	List<Pedido> findByEmailHmac(String emailHmac);

	/** Ha pedido criado depois deste com o mesmo e-mail (pelo HMAC, sem decifrar nada). */
	@Query("select count(q) > 0 from Pedido p, Pedido q where p.id = :id and q.emailHmac = p.emailHmac and q.criadoEm > p.criadoEm")
	boolean temMaisNovoDoMesmoEmail(UUID id);

	/** Ids do titular (LGPD): pelo HMAC do e-mail canonico ou pelo dono; {@code donos} nunca vazio (lista com um id impossivel). */
	@Query("select p.id from Pedido p where p.emailHmac = :emailHmac or p.usuarioId in :donos order by p.criadoEm, p.id")
	List<UUID> doTitular(String emailHmac, java.util.Collection<Long> donos);

	@Query("select distinct p.cpfHmac from Pedido p where p.id in :ids and p.cpfHmac is not null")
	List<String> cpfHmacs(java.util.Collection<UUID> ids);

	@Modifying(flushAutomatically = true, clearAutomatically = true)
	@Query("delete from Pedido p where p.id in :ids")
	int apagar(java.util.Collection<UUID> ids);

	/** Pedidos do usuario no intervalo (inclusivo), mais recentes primeiro. */
	List<Pedido> findByUsuarioIdAndCriadoEmBetweenOrderByCriadoEmDesc(Long usuarioId, Instant de, Instant ate, Limit limite);

	@Query("select count(p) > 0 from Pedido p where p.status = me.clama.pedido.StatusPedido.AGUARDANDO_CONFIRMACAO_EMAIL and p.criadoEm >= :desde and (p.emailHmac = :emailHmac or p.cpfHmac = :cpfHmac)")
	boolean existePendente(String emailHmac, String cpfHmac, Instant desde);

	@Query("select count(p) > 0 from Pedido p where p.cpfHmac = :cpfHmac and p.usuarioId is not null")
	boolean cpfTemDono(String cpfHmac);

	@Query("select count(p) from Pedido p where p.enviadaEm < :antesDe and p.pedidoOracao is not null")
	int contarTextosParaPurgar(Instant antesDe);

	/** Zera o texto do pedido e o risco que a triagem tirou dele (a oracao fica). Irreversivel. */
	@Transactional
	@Modifying(flushAutomatically = true, clearAutomatically = true)
	@Query("update Pedido p set p.pedidoOracao = null, p.risco = null where p.enviadaEm < :antesDe and p.pedidoOracao is not null")
	int purgarTextos(Instant antesDe);

	@Query("select count(p) from Pedido p where p.status = me.clama.pedido.StatusPedido.AGUARDANDO_CONFIRMACAO_EMAIL and p.criadoEm < :antesDe")
	int contarPendentesAntes(Instant antesDe);

	@Modifying(flushAutomatically = true, clearAutomatically = true)
	@Query("update Pedido p set p.status = me.clama.pedido.StatusPedido.CONFIRMACAO_EXPIRADA, p.atualizadoEm = :agora where p.status = me.clama.pedido.StatusPedido.AGUARDANDO_CONFIRMACAO_EMAIL and p.criadoEm < :antesDe")
	int expirarPendentesAntes(Instant antesDe, Instant agora);

	@Query("""
			select p.id from Pedido p where p.status in (me.clama.pedido.StatusPedido.PAGO, me.clama.pedido.StatusPedido.GERANDO_ORACAO,
			me.clama.pedido.StatusPedido.ORACAO_GERADA, me.clama.pedido.StatusPedido.AGUARDANDO_NOVA_TENTATIVA)
			and p.atualizadoEm < :antesDe order by p.atualizadoEm""")
	List<UUID> parados(Instant antesDe);
}
