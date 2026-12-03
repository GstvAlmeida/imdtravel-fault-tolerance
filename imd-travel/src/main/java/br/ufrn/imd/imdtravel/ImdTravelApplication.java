package br.ufrn.imd.imdtravel;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

import java.security.Security;

@SpringBootApplication
@EnableScheduling // Habilita o worker periódico (flushPendingBonuses) para drenar o outbox
public class ImdTravelApplication {

	public static void main(String[] args) {
		// Desativa cache de DNS da JVM para reconhecer novos IPs após recriação/crash de containers
		Security.setProperty("networkaddress.cache.ttl", "0");
		SpringApplication.run(ImdTravelApplication.class, args);
	}
}