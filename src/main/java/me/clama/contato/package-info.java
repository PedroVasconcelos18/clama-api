/** Formulario de contato do site: valida, passa pelo Turnstile e manda um e-mail ao admin. Nao guarda nada no banco. */
@ApplicationModule(allowedDependencies = { "infra" })
package me.clama.contato;

import org.springframework.modulith.ApplicationModule;
