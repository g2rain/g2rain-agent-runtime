package com.g2rain.agent.runtime.client;

import com.g2rain.infra.api.I18nMessageApi;
import org.springframework.web.service.annotation.HttpExchange;

@HttpExchange("/i18n_message")
public interface RuntimeMessageClient extends I18nMessageApi {

}
