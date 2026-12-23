package com.example.paygenix.config;

import com.example.paygenix.cache.CacheNames;
import com.example.paygenix.dto.response.LegalDocumentResponse;
import org.springframework.boot.cache.autoconfigure.RedisCacheManagerBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.cache.RedisCacheConfiguration;
import org.springframework.data.redis.cache.RedisCacheWriter;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.serializer.GenericJacksonJsonRedisSerializer;
import org.springframework.data.redis.serializer.JacksonJsonRedisSerializer;
import org.springframework.data.redis.serializer.RedisSerializationContext.SerializationPair;
import org.springframework.data.redis.serializer.StringRedisSerializer;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;

@Configuration
public class RedisConfig {

    @Bean(name = "redisTemplate")
    public RedisTemplate<String, Object> redisTemplate(RedisConnectionFactory connectionFactory) {
        ObjectMapper objectMapper = JsonMapper.builder().build();

        GenericJacksonJsonRedisSerializer serializer =
                new GenericJacksonJsonRedisSerializer(objectMapper);

        StringRedisSerializer stringRedisSerializer = new StringRedisSerializer();

        RedisTemplate<String, Object> template = new RedisTemplate<>();
        template.setConnectionFactory(connectionFactory);

        template.setKeySerializer(stringRedisSerializer);
        template.setHashKeySerializer(stringRedisSerializer);
        template.setValueSerializer(serializer);
        template.setHashValueSerializer(serializer);

        template.afterPropertiesSet();
        return template;
    }

    // Entries need an explicit TTL: per-cache configs start from defaultCacheConfig(), which never expires.
    // Legal documents change by SQL, with no eviction.
    private static final Duration LEGAL_DOCUMENT_TTL = Duration.ofHours(1);

    // One concrete type per cache: JSON without embedded class names, so cached bytes cannot pick the type to build.
    // Immediate writes: with Lettuce the default writer evicts asynchronously, so a read right after an update could still see old data.
    @Bean
    public RedisCacheManagerBuilderCustomizer jsonCacheSerializers(RedisConnectionFactory connectionFactory) {
        ObjectMapper mapper = JsonMapper.builder().build();
        // Unknown cache names fail fast instead of being created with Boot defaults (no TTL, JDK serialization).
        return builder -> builder
                .disableCreateOnMissingCache()
                .cacheWriter(RedisCacheWriter.create(connectionFactory, writer -> writer.immediateWrites()))
                .withCacheConfiguration(CacheNames.LEGAL_DOCUMENT_BY_TYPE,
                        json(new JacksonJsonRedisSerializer<>(mapper, LegalDocumentResponse.class), LEGAL_DOCUMENT_TTL));
    }

    private static RedisCacheConfiguration json(JacksonJsonRedisSerializer<?> serializer, Duration ttl) {
        return RedisCacheConfiguration.defaultCacheConfig().entryTtl(ttl)
                .serializeValuesWith(SerializationPair.fromSerializer(serializer));
    }
}
