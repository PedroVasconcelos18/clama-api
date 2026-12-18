package me.clama.contato.web;

import me.clama.infra.seguranca.RespostasDeSeguranca;
import me.clama.infra.seguranca.SegurancaConfig;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;

/** Anonimo com CSRF, como o cadastro: o front pega o cookie XSRF antes. */
@Configuration
class SegurancaDoContato {

	@Bean
	@Order(37)
	SecurityFilterChain cadeiaDoContato(HttpSecurity http, RespostasDeSeguranca respostas) throws Exception {
		return SegurancaConfig.aplicarPadrao(http, respostas)
				.securityMatcher(PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/api/contato"))
				.authorizeHttpRequests(a -> a.anyRequest().permitAll())
				.build();
	}
}
