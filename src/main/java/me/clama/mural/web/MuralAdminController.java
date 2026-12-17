package me.clama.mural.web;

import java.util.List;
import me.clama.mural.interno.Mural;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Moderacao do mural (ADMIN, pela cadeia padrao): a fila, aprovar (editando o trecho, se preciso) e recusar com motivo. */
@RestController
@RequestMapping("/api/admin/mural")
class MuralAdminController {

	enum StatusNoMural { PENDENTE, PUBLICADO, RECUSADO }

	record AprovacaoNoMural(String trecho) {}

	record RecusaNoMural(String motivo) {}

	private final Mural mural;

	MuralAdminController(Mural mural) {
		this.mural = mural;
	}

	@GetMapping
	List<Mural.ClamorParaAdmin> filaDoMural(@RequestParam(defaultValue = "PENDENTE") StatusNoMural status) {
		return mural.fila(status.name());
	}

	@PostMapping("/{id}/aprovar")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void aprovarNoMural(@PathVariable long id, @RequestBody(required = false) AprovacaoNoMural corpo, Authentication auth) {
		mural.aprovar(Long.parseLong(auth.getName()), id, corpo == null ? null : corpo.trecho());
	}

	@PostMapping("/{id}/recusar")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void recusarNoMural(@PathVariable long id, @RequestBody RecusaNoMural corpo, Authentication auth) {
		mural.recusar(Long.parseLong(auth.getName()), id, corpo.motivo());
	}
}
