# MixAuth

[English](../../README.md) | [简体中文](README.zh.md) | [Español](README.es.md) | Português (Brasil) | [Русский](README.ru.md)

Adiciona autenticação de login para servidores NeoForge executados em modo offline.

Principais recursos:

- Distingue automaticamente entre jogadores premium e offline durante o handshake de login.
- Para jogadores premium, este mod oferece em um servidor em modo offline a mesma experiência de login, segurança na verificação de conta e criptografia do tráfego de um servidor em modo online.
- Para jogadores offline, oferece registro e login padrão com senha: antes da autenticação, restringe o movimento, bloqueia interações e chat e oculta o inventário real, além de oferecer armazenamento seguro de senhas, proteção contra força bruta e login sem senha por tempo limitado.

## Ambiente

Cada JAR é direcionado à sua versão específica do Minecraft.

| Minecraft | NeoForge | Java |
| --- | --- | --- |
| `1.21.1` | `21.1.1+` | `21+` |
| `1.21.5` | `21.5.74+` | `21+` |
| `1.21.8` | `21.8.9+` | `21+` |
| `1.21.11` | `21.11.42+` | `21+` |
| `26.1.2` | `26.1.2.71+` | `25+` |
| `26.2` | `26.2.0.57+` | `25+` |
| `26.3` | `26.3.0.76+` | `25+` |

## Recursos

### 1. Seleção Automática do Modo de Login

- Quando um jogador entra pela primeira vez, o mod determina automaticamente se deve usar o modo online ou offline e registra o resultado na lista de jogadores conhecidos. Essa etapa ocorre durante o handshake ao entrar no servidor, sem que o jogador perceba.
- Nos logins seguintes, o mod seleciona o modo de login com base nessa lista. Jogadores premium são autenticados durante o handshake, enquanto jogadores offline se registram ou fazem login no servidor.
- Administradores podem usar `auth remove <UUID|nomeDeUsuário>` para excluir todos os dados armazenados de um jogador: seu registro na lista de jogadores conhecidos, senha offline, registros de bloqueio e registros de login sem senha. Na próxima vez que entrar, o mod o tratará como um jogador novo.

### 2. Autenticação de Jogadores Premium

- Quando um jogador se conecta ao servidor, o mod inicia ativamente o handshake em modo online e verifica a sessão do jogador com a Mojang durante a fase de handshake.
- Se a verificação for bem-sucedida, o jogador entra com sua identidade de conta autenticada; se falhar, o jogador é impedido de entrar no servidor, oferecendo a mesma experiência de um servidor em modo online.
- Jogadores premium autenticados usam seu UUID do modo online em vez de um UUID gerado pelo servidor em modo offline. Isso permite que mods que dependem de UUIDs do modo online, como Figura e FTB Chunks, além das skins oficiais da conta, funcionem corretamente.

### 3. Registro e Login por Senha para Jogadores Offline

- Jogadores offline não registrados podem usar `register <senha> <confirmarSenha>` para se registrar ao entrar pela primeira vez.
- Jogadores offline registrados podem usar `login <senha>` para fazer login.
- Jogadores que já estão no jogo podem usar `auth changepassword <senha> <confirmarSenha>` para alterar sua senha offline.

### 4. Janela de Login Sem Senha para Jogadores Offline

- Depois que um jogador offline registrado faz login com sucesso, o mod salva um registro de login confiável para a combinação do UUID da conta com o endereço IP.
- O jogador pode entrar novamente sem digitar uma senha se usar o mesmo UUID e endereço IP dentro da janela de tempo configurada. Defina a janela como `0` para desativar o login sem senha.
- Proteção contra colisão de IP: se um endereço IP estiver associado a múltiplos UUIDs dentro dessa janela, todos esses UUIDs perdem a elegibilidade para login sem senha e passam a exigir uma senha.

### 5. Restrições Antes da Autenticação de Jogadores Offline

Até que um jogador offline se registre ou faça login, ele permanece em estado de autenticação pendente. Durante esse período, o mod:

- Muda o jogador para o modo espectador.
- Trava o jogador em sua posição atual e aplica continuamente o efeito de Cegueira.
- Envia uma visualização de inventário vazia para ocultar o conteúdo real do inventário.
- Bloqueia chat, ataques, interação com blocos, abertura de contêineres, descarte de itens e outras ações de jogo.
- Permite apenas os comandos de autenticação `register` e `login`.

### 6. Mecanismos de Segurança

- **Armazenamento de senha com BCrypt e salt**: Senhas offline são armazenadas no banco de dados como hashes BCrypt com salt, nunca em texto simples. Cada hash usa um novo salt aleatório. O fator de custo é configurável e o padrão é 12.
- **Limites de comprimento de senha**: O registro, a alteração de senha e a definição de senha por administradores aplicam as mesmas verificações de tamanho mínimo e máximo.
- **Lista negra de senhas**: Senhas fracas comuns listadas na lista negra são rejeitadas usando correspondência que não diferencia maiúsculas de minúsculas. O arquivo da lista negra é criado automaticamente na primeira inicialização e os administradores podem editá-lo diretamente com uma senha por linha.
- **Limites de tentativas de login e bloqueios temporários**: Atingir o número máximo de tentativas de senha incorretas durante uma única sessão pendente desconecta o jogador e bloqueia temporariamente o login offline dessa conta, limitando tentativas repetidas. Tanto o limite de tentativas quanto a duração do bloqueio são configuráveis.
- **Tempo limite de login**: Jogadores offline registrados devem fazer login dentro do tempo limite configurado ou serão desconectados, evitando que permaneçam indefinidamente no estado de autenticação pendente.
- **Invalidação de registros de login sem senha**: Alterar uma senha offline ou ter a senha redefinida por um administrador limpa os registros de login confiáveis existentes do jogador, impedindo que esses registros sejam reutilizados para login sem senha.

### 7. Comandos Adicionais de Gerenciamento da Whitelist

No modo offline (`online-mode=false`), o comando nativo `/whitelist` do servidor tem uma falha evidente que torna muito difícil manter um servidor offline com a whitelist ativada:

- **O UUID da Mojang é consultado primeiro**: Mesmo com o servidor em modo offline, o comando nativo `/whitelist add <jogador>` ainda consulta primeiro a Mojang pela rede para obter o UUID premium (ou usa o cache local `usercache.json`). Quando o nome de um jogador offline coincide com o de qualquer conta premium real, a whitelist nativa grava o UUID premium por engano, de modo que o jogador offline fica "adicionado à whitelist", mas continua sendo rejeitado ao entrar porque seu UUID offline não corresponde.

O MixAuth oferece um comando independente de gerenciamento da whitelist para administradores, `/auth whitelist`, no qual o administrador especifica explicitamente o modo de identidade (`ONLINE` / `OFFLINE`) e edita e grava diretamente o `whitelist.json` nativo. Ele é totalmente compatível com o mecanismo nativo `/whitelist on|off|reload` e com o fluxo de handshake de login.

## Configuração

### Arquivo de Configuração

- O arquivo de configuração está localizado em `config/mixauth-server.toml`.
- O NeoForge carrega esse arquivo a partir do diretório global `config/` usando suas regras de configuração `COMMON` (`LOCAL` na 26.3+).
- Recomendamos reiniciar o servidor após alterar a configuração para garantir que todos os ajustes de autenticação atualizados entrem em vigor.

### Configuração Padrão

```toml
[database]
path = "mixauth/mixauth"

[offline_login]
max_login_attempts = 3
temporary_block_minutes = 5
trusted_login_window_hours = 24
login_timeout_minutes = 5
prompt_interval_seconds = 5
bcrypt_cost = 12
min_password_length = 1
max_password_length = 72
password_blacklist_path = "mixauth/password_blacklist.txt"
unicode_username_policy = "BLOCK"
unicode_password_policy = "ALLOW"

[online_validation]
connect_timeout_seconds = 10
request_timeout_seconds = 10
pending_handshake_ttl_seconds = 120
fallback_on_rate_limit = true
rate_limit_cooldown_seconds = 30

[localization]
default_language = "en_us"
auto_detect_player_language = true

[logging]
level = "INFO"
debug_to_info = false
audit_login = true
```

### Principais Opções de Configuração

| Opção | Descrição |
| --- | --- |
| `database.path` | Caminho base para o banco de dados H2. Caminhos relativos são resolvidos em relação ao diretório raiz do servidor. O padrão cria `mixauth/mixauth.mv.db`. |
| `offline_login.max_login_attempts` | Número máximo de tentativas de senha incorretas permitidas a cada vez que um jogador aguarda login. |
| `offline_login.temporary_block_minutes` | Duração do bloqueio temporário aplicado ao atingir o número máximo de tentativas de senha incorretas. |
| `offline_login.trusted_login_window_hours` | Janela de login sem senha para o mesmo UUID e endereço IP. |
| `offline_login.login_timeout_minutes` | Tempo limite para que um jogador offline registrado faça login enquanto aguarda autenticação. |
| `offline_login.prompt_interval_seconds` | Intervalo entre avisos repetidos de registro ou login enquanto aguarda autenticação. |
| `offline_login.bcrypt_cost` | Fator de custo do BCrypt usado para gerar o hash das senhas offline. |
| `offline_login.min_password_length` | Comprimento mínimo da senha em caracteres Unicode (padrão 1, intervalo 1–72). Senhas acima de 72 bytes UTF-8 são rejeitadas pelo BCrypt. |
| `offline_login.max_password_length` | Comprimento máximo da senha em caracteres Unicode (padrão 72, intervalo 1–72). Senhas acima de 72 bytes UTF-8 são rejeitadas pelo BCrypt. |
| `offline_login.password_blacklist_path` | Caminho para o arquivo externo de lista negra de senhas. Use uma senha por linha; linhas começando com `#` são comentários. Se o arquivo estiver ausente na primeira inicialização, o mod o cria automaticamente a partir dos recursos empacotados. Caminhos relativos são resolvidos em relação ao diretório raiz do servidor. O padrão cria `mixauth/password_blacklist.txt`. |
| `offline_login.unicode_username_policy` | Política para nomes de usuário offline não ASCII (`ALLOW`, `LEGACY_ONLY` ou `BLOCK`, padrão `BLOCK`). `BLOCK` restringe o login a ASCII imprimível vanilla (`StringUtil.isValidPlayerName`); `LEGACY_ONLY` permite apenas contas já registradas em `offline_users` que passem no filtro de segurança Unicode; `ALLOW` aceita nomes Unicode seguros de 1–16 unidades UTF-16. Nota: não há normalização NFC (NFD vs. NFC entre dispositivos pode gerar UUIDs offline diferentes), comandos vanilla como `/tp` ou `/ban` exigem `@a[name="..."]` ou UUID, e a filtragem não impede totalmente falsificação por homóglifos. |
| `offline_login.unicode_password_policy` | Política para senhas offline não ASCII (`ALLOW`, `LEGACY_ONLY` ou `BLOCK`, padrão `ALLOW`). `ALLOW` permite senhas Unicode em todos os comandos; `LEGACY_ONLY` exige ASCII imprimível (`0x21`–`0x7E`) em `/register`, `/auth changepassword` e `/auth setpassword`, mantendo suporte a senhas Unicode existentes em `/login`; `BLOCK` exige ASCII imprimível também em `/login`. |
| `online_validation.connect_timeout_seconds` | Tempo limite para conectar-se aos serviços da Mojang. |
| `online_validation.request_timeout_seconds` | Tempo limite para requisições aos serviços da Mojang. |
| `online_validation.pending_handshake_ttl_seconds` | Por quanto tempo um handshake em modo online pendente é mantido durante o login. |
| `online_validation.fallback_on_rate_limit` | Define se o fallback deve ser ativado quando os serviços da Mojang retornarem HTTP 429 por limite de taxa (padrão `true`). Quando ativado, UUIDs offline confirmados localmente seguem normalmente para a autenticação offline, enquanto UUIDs desconhecidos passam diretamente para o handshake em modo online; quando desativado (`false`), o jogador é desconectado imediatamente ao receber 429. |
| `online_validation.rate_limit_cooldown_seconds` | Duração base de cooldown em segundos após HTTP 429 na pré-consulta de perfil quando `fallback_on_rate_limit` está ativado e `Retry-After` está ausente (padrão `30`, intervalo `0`–`600`). Respostas 429 consecutivas usam backoff exponencial até `max(base, 300)`s; `0` desativa o cache de cooldown. |
| `localization.default_language` | Idioma padrão dos avisos. Valores suportados: `zh_cn`, `en_us`, `es_es`, `pt_br`, `ru_ru`. |
| `localization.auto_detect_player_language` | Define se os avisos devem ser exibidos no idioma do cliente do jogador após o login, caso esse idioma seja suportado. |
| `logging.level` | Limite de log no nível do módulo MixAuth (`OFF` / `ERROR` / `WARN` / `INFO` / `DEBUG`, padrão `INFO`). Chamadas de log abaixo do limite são suprimidas; no padrão `INFO`, apenas o resumo de inicialização e avisos de anomalias são emitidos, e o fluxo normal de login permanece silencioso. Pode ser substituído pela propriedade JVM `-Dmixauth.log_level=<LEVEL>`. |
| `logging.debug_to_info` | Quando `logging.level = "DEBUG"`, define se os logs de diagnóstico `DEBUG` recebem o prefixo `[DEBUG]` e são emitidos no nível `INFO` subjacente (padrão `false`), para que os administradores possam diagnosticar diretamente no console e no `latest.log` sem editar o `log4j2.xml`. |
| `logging.audit_login` | Define se um único log de auditoria `INFO` conciso deve ser emitido quando um jogador conclui a autenticação e entra no jogo (padrão `true`), registrando o nome de usuário e o método de autenticação (`ONLINE`, ou `OFFLINE` com `password` / `trusted` / `register`). |

Notas adicionais:

- O idioma do jogador não pode ser determinado com confiabilidade durante o handshake, portanto essa fase sempre usa `localization.default_language`.
- O servidor sempre gera os UUIDs de jogadores offline a partir do nome de usuário calculando o hash de `OfflinePlayer:<nomeDeUsuário>`, garantindo que o mesmo nome de usuário receba o mesmo UUID em cada login.
- Alterar uma senha offline ou ter um administrador redefinindo-a limpa os registros de login confiáveis existentes.
- Quando a API de serviços da Mojang (com limite no lado da Mojang de cerca de 200 requisições por IP a cada 2 minutos) aciona a limitação de taxa HTTP 429 e `fallback_on_rate_limit` está ativado (ativado por padrão), jogadores recorrentes já conhecidos e jogadores premium conseguem fazer login normalmente; apenas alguns novos jogadores offline que usam UUIDs desconhecidos fora do padrão (como UUIDs aleatórios) serão direcionados ao handshake em modo online e recusados na etapa de verificação, sem serem gravados na lista de jogadores conhecidos, podendo entrar no modo offline normalmente assim que o limite de taxa terminar.

## Comandos

### Comandos de Jogador

| Comando | Descrição |
| --- | --- |
| `register <senha> <confirmarSenha>` | Define uma senha offline pela primeira vez. Jogadores que já estão no jogo mas ainda não definiram uma senha offline também podem usar este comando para criar uma. |
| `login <senha>` | Faz login usando sua senha offline. |
| `auth changepassword <senha> <confirmarSenha>` | Altera sua senha offline. |

### Comandos de Administrador

| Comando | Descrição |
| --- | --- |
| `auth setpassword <UUID\|nomeDeUsuário> <senha> <confirmarSenha>` | Define ou redefine a senha offline do jogador especificado. Nomes com caracteres não ASCII ou espaços devem ser colocados entre aspas (por exemplo, `"Jogador Um"`); o autocompletar com Tab adiciona aspas automaticamente. |
| `auth remove <UUID\|nomeDeUsuário>` | Exclui todos os dados armazenados do jogador especificado: sua entrada na lista de jogadores conhecidos, senha offline, registros de bloqueio e registros de login sem senha. Na próxima vez que entrar, o mod o tratará como um jogador novo. Nomes com caracteres não ASCII ou espaços devem ser colocados entre aspas; o autocompletar com Tab adiciona aspas automaticamente. |
| `auth whitelist add <ONLINE\|OFFLINE> <nomeDeUsuário>` | Adiciona um jogador à whitelist nativa no modo de identidade indicado (premium `ONLINE` ou offline `OFFLINE`), contornando o `usercache.json` nativo e conflitos de nomes premium. Nomes com caracteres não ASCII devem ser colocados entre aspas duplas (por exemplo, `"João"`). |
| `auth whitelist remove <ONLINE\|OFFLINE> <UUID\|nomeDeUsuário>` | Remove com precisão uma entrada da whitelist nativa no modo de identidade indicado; quando nenhuma entrada `ONLINE` é encontrada localmente, o UUID atual é consultado automaticamente na API da Mojang (para lidar com mudanças de nome premium); o autocompletar com Tab é isolado por modo e escapa automaticamente nomes não ASCII. |
| `auth whitelist list` | Lista todos os jogadores da whitelist nativa e indica com o UUID se cada entrada é premium (`ONLINE`) ou offline (`OFFLINE`), com base no UUID offline padrão. |

## Compilação

```powershell
./matrix-build.bat
```

No Linux / macOS:

```bash
./matrix-build.sh
```

Os artefatos compilados são gravados em `dist/` por padrão.
