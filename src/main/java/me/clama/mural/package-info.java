/**
 * Mural de intercessao (Onda 2): o clamor que a pessoa escolhe abrir, numa copia (trecho) moderada pelo admin antes de ir
 * ao ar, e as oracoes de quem tem conta (uma por conta, com uma frase pronta opcional). Depende de conta, pedido e infra;
 * ninguem depende dele (as FKs com CASCADE levam o trecho junto na exclusao LGPD).
 */
@ApplicationModule(allowedDependencies = { "conta", "pedido", "infra" })
package me.clama.mural;

import org.springframework.modulith.ApplicationModule;
