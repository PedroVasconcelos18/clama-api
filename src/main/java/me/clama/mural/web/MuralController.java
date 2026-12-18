package me.clama.mural.web;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import me.clama.infra.seguranca.ClienteIp;
import me.clama.mural.interno.Mural;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Mural publico, orar e denunciar; e o autor abrindo, acompanhando e revogando os proprios clamores. */
@RestController
@Validated
class MuralController {

	record OracaoPedida(Integer palavra) {}

	record PublicacaoNoMural(UUID pedidoId, String trecho, boolean comNome, boolean consentimento) {}

	private final Mural mural;

	MuralController(Mural mural) {
		this.mural = mural;
	}

	@GetMapping("/api/mural")
	Mural.PaginaDoMural verMural(@RequestParam(required = false) @Size(max = 20) String tema,
			@RequestParam(required = false) Instant antesDe, @RequestParam(required = false) Long antesId, Authentication auth,
			HttpServletRequest req) {
		var viewer = auth == null || auth instanceof AnonymousAuthenticationToken ? null : Long.valueOf(auth.getName());
		return mural.listar(viewer, tema == null || tema.isBlank() ? null : tema, antesDe, antesId, ClienteIp.de(req));
	}

	@PostMapping("/api/mural/{id}/oracoes")
	Mural.OracaoNoMural orarNoMural(@PathVariable long id, @RequestBody(required = false) OracaoPedida corpo, Authentication auth) {
		return mural.orar(Long.parseLong(auth.getName()), id, corpo == null ? null : corpo.palavra());
	}

	@PostMapping("/api/mural/{id}/denuncia")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void denunciarNoMural(@PathVariable long id, Authentication auth) {
		mural.denunciar(Long.parseLong(auth.getName()), id);
	}

	@GetMapping("/api/mural/meus")
	List<Mural.MeuClamor> meusNoMural(Authentication auth) {
		return mural.meus(Long.parseLong(auth.getName()));
	}

	@PostMapping("/api/mural/meus")
	@ResponseStatus(HttpStatus.CREATED)
	Mural.MeuClamor publicarNoMural(@RequestBody PublicacaoNoMural corpo, Authentication auth) {
		return mural.publicar(Long.parseLong(auth.getName()), corpo.pedidoId(), corpo.trecho(), corpo.comNome(), corpo.consentimento());
	}

	@DeleteMapping("/api/mural/meus/{id}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void revogarDoMural(@PathVariable long id, Authentication auth) {
		mural.revogar(Long.parseLong(auth.getName()), id);
	}
}
