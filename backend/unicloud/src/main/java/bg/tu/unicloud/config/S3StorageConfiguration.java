package bg.tu.unicloud.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

import java.net.URI;

@Configuration
@ConditionalOnProperty(name = "storage.provider", havingValue = "s3", matchIfMissing = true)
public class S3StorageConfiguration {

    @Bean
    S3Client s3Client(
            @Value("${storage.s3.endpoint:http://localhost:9000}") URI endpoint,
            @Value("${storage.s3.region:us-east-1}") String region,
            @Value("${storage.s3.access-key:minioadmin}") String accessKey,
            @Value("${storage.s3.secret-key:minioadmin}") String secretKey) {
        return S3Client.builder()
                .endpointOverride(endpoint)
                .region(Region.of(region))
                .credentialsProvider(credentials(accessKey, secretKey))
                .serviceConfiguration(S3Configuration.builder().pathStyleAccessEnabled(true).build())
                .build();
    }

    @Bean
    S3Presigner s3Presigner(
            @Value("${storage.s3.public-endpoint:}") String publicEndpoint,
            @Value("${storage.s3.endpoint:http://localhost:9000}") URI endpoint,
            @Value("${storage.s3.region:us-east-1}") String region,
            @Value("${storage.s3.access-key:minioadmin}") String accessKey,
            @Value("${storage.s3.secret-key:minioadmin}") String secretKey) {
        S3Presigner.Builder builder = S3Presigner.builder()
                .region(Region.of(region))
                .credentialsProvider(credentials(accessKey, secretKey))
                .serviceConfiguration(S3Configuration.builder().pathStyleAccessEnabled(true).build());
        builder.endpointOverride(publicEndpoint.isBlank() ? endpoint : URI.create(publicEndpoint));
        return builder.build();
    }

    @Bean
    @ConditionalOnProperty(name = "storage.s3.create-bucket-if-missing", havingValue = "true")
    BucketInitialization bucketInitialization(
            S3Client s3Client,
            @Value("${storage.s3.bucket:unicloud}") String bucket) {
        return new BucketInitialization(s3Client, bucket);
    }

    private static StaticCredentialsProvider credentials(String accessKey, String secretKey) {
        return StaticCredentialsProvider.create(AwsBasicCredentials.create(accessKey, secretKey));
    }

    static class BucketInitialization {
        BucketInitialization(S3Client s3Client, String bucket) {
            try {
                s3Client.headBucket(request -> request.bucket(bucket));
            } catch (software.amazon.awssdk.services.s3.model.S3Exception e) {
                if (e.statusCode() != 404) {
                    throw new IllegalStateException("Could not verify configured S3 bucket: " + bucket, e);
                }
                s3Client.createBucket(request -> request.bucket(bucket));
            }
        }
    }
}
