package me.clama.mural.web;

import me.clama.infra.seguranca.RespostasDeSeguranca;
import me.clama.infra.seguranca.SegurancaConfig;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;

/** Ler o mural e anonimo (com a sessao, para marcar "voce ja orou"); orar, denunciar e publicar exigem conta. O admin fica na cadeia padrao. */
@Configuration
class SegurancaDoMural {

	@Bean
	@Order(50)
	SecurityFilterChain cadeiaDoMural(HttpSecurity http, RespostasDeSeguranca respostas) throws Exception {
		return SegurancaConfig.aplicarPadrao(http, respostas)
				.securityMatcher("/api/mural", "/api/mural/**")
				.authorizeHttpRequests(a -> a
						.requestMatchers(HttpMethod.GET, "/api/mural").permitAll()
						.anyRequest().authenticated())
				.build();
	}
}
