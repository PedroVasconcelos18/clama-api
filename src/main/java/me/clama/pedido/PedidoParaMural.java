package me.clama.pedido;

/** O que o mural precisa para aceitar o clamor: dono, status, tema e a triagem de crise ({@code risco} nulo = nao triado). Sem PII. */
public record PedidoParaMural(Long dono, StatusPedido status, String tema, Boolean risco) {}
