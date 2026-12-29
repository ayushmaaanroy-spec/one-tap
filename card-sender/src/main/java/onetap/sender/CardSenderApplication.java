package onetap.sender;

import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.web.client.RestClient;

@SpringBootApplication
@EnableScheduling
public class CardSenderApplication {

    public static void main(String[] args) {
        SpringApplication.run(CardSenderApplication.class, args);
    }

    /** The way to reach the posting service. The timeout covers connecting and waiting for the reply. */
    @Bean
    RestClient postingService(@Value("${posting.url}") String url, @Value("${posting.timeout}") Duration timeout) {
        var requests = new JdkClientHttpRequestFactory();
        requests.setReadTimeout(timeout);
        return RestClient.builder().baseUrl(url).requestFactory(requests).build();
    }
}
