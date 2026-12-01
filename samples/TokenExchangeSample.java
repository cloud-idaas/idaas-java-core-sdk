
import com.cloud_idaas.core.factory.IDaaSCredentialProviderFactory;
import com.cloud_idaas.core.provider.IDaaSTokenExchangeCredentialProvider;
import com.cloud_idaas.core.domain.constants.OAuth2Constants;

public class TokenExchangeSample {

    public static void main(String[] args) {

        // Initialize the factory with configuration
        IDaaSCredentialProviderFactory.init();

        // The subject token to exchange
        String subjectToken = System.getenv("IDAAS_SAMPLE_SUBJECT_TOKEN");
        if (subjectToken == null || subjectToken.trim().isEmpty()) {
            throw new IllegalArgumentException("Set IDAAS_SAMPLE_SUBJECT_TOKEN before running the exchange sample");
        }

        //  Get Token Exchange credential provider with scope from config file
        // IDaaSTokenExchangeCredentialProvider tokenExchangeCredentialProvider =
        //                IDaaSCredentialProviderFactory.getIDaaSTokenExchangeCredentialProvider();

        // scope format: <audience>|<scope>
        String scope = "api.example.com|read:file";
        // Get Token Exchange credential provider with scope specified by parameter
        IDaaSTokenExchangeCredentialProvider tokenExchangeCredentialProvider =
                IDaaSCredentialProviderFactory.getIDaaSTokenExchangeCredentialProvider(scope);

        // perform token exchange
        String accessToken = tokenExchangeCredentialProvider.getIssuedToken(
                subjectToken,
                OAuth2Constants.ACCESS_TOKEN_TYPE,
                OAuth2Constants.ACCESS_TOKEN_TYPE
        );

        if (accessToken == null || accessToken.trim().isEmpty()) {
            throw new IllegalStateException("No access token returned");
        }
        System.out.println("Access token obtained");
    }
}