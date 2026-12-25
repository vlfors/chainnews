package dev.vlfors.chainnews;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.modulith.Modulithic;

@SpringBootApplication
@Modulithic(systemName = "ChainNews")
public class ChainNewsApplication {

    public static void main(String[] args) {
        SpringApplication.run(ChainNewsApplication.class, args);
    }
}
