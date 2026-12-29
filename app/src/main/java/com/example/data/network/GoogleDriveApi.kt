package com.example.data.network

import com.squareup.moshi.JsonClass
import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.Field
import retrofit2.http.FormUrlEncoded
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.PATCH
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query
import retrofit2.http.Streaming

@JsonClass(generateAdapter = true)
data class OAuthTokenResponse(
    val access_token: String? = null,
    val refresh_token: String? = null,
    val expires_in: Long = 3600L,
    val token_type: String? = null,
    val scope: String? = null,
    val error: String? = null,
    val error_description: String? = null
)

@JsonClass(generateAdapter = true)
data class GoogleUserInfoResponse(
    val id: String? = null,
    val email: String? = null,
    val name: String? = null,
    val picture: String? = null
)

@JsonClass(generateAdapter = true)
data class DriveAboutResponse(
    val storageQuota: DriveStorageQuota? = null,
    val user: DriveAboutUser? = null
)

@JsonClass(generateAdapter = true)
data class DriveStorageQuota(
    val limit: String? = null,
    val usage: String? = null,
    val usageInDrive: String? = null,
    val usageInDriveTrash: String? = null
)

@JsonClass(generateAdapter = true)
data class DriveAboutUser(
    val displayName: String? = null,
    val emailAddress: String? = null,
    val photoLink: String? = null
)

@JsonClass(generateAdapter = true)
data class DriveFileDto(
    val id: String = "",
    val name: String = "",
    val mimeType: String = "application/octet-stream",
    val size: String? = null,
    val parents: List<String>? = null,
    val webViewLink: String? = null,
    val thumbnailLink: String? = null,
    val md5Checksum: String? = null,
    val trashed: Boolean? = false,
    val modifiedTime: String? = null
)

@JsonClass(generateAdapter = true)
data class DriveFileListResponse(
    val files: List<DriveFileDto> = emptyList(),
    val nextPageToken: String? = null
)

@JsonClass(generateAdapter = true)
data class DriveStartPageTokenResponse(
    val startPageToken: String? = null
)

@JsonClass(generateAdapter = true)
data class DriveChangeDto(
    val fileId: String = "",
    val removed: Boolean? = false,
    val file: DriveFileDto? = null
)

@JsonClass(generateAdapter = true)
data class DriveChangesResponse(
    val nextPageToken: String? = null,
    val newStartPageToken: String? = null,
    val changes: List<DriveChangeDto> = emptyList()
)

@JsonClass(generateAdapter = true)
data class DriveCreateFolderRequest(
    val name: String,
    val mimeType: String = "application/vnd.google-apps.folder",
    val parents: List<String>? = null
)

@JsonClass(generateAdapter = true)
data class DriveUpdateFileRequest(
    val name: String? = null,
    val trashed: Boolean? = null
)

interface GoogleOAuthApi {
    @FormUrlEncoded
    @POST("https://oauth2.googleapis.com/token")
    suspend fun exchangeAuthorizationCode(
        @Field("client_id") clientId: String,
        @Field("code") code: String,
        @Field("code_verifier") codeVerifier: String,
        @Field("redirect_uri") redirectUri: String,
        @Field("grant_type") grantType: String = "authorization_code"
    ): Response<OAuthTokenResponse>

    @FormUrlEncoded
    @POST("https://oauth2.googleapis.com/token")
    suspend fun refreshAccessToken(
        @Field("client_id") clientId: String,
        @Field("refresh_token") refreshToken: String,
        @Field("grant_type") grantType: String = "refresh_token"
    ): Response<OAuthTokenResponse>

    @FormUrlEncoded
    @POST("https://oauth2.googleapis.com/revoke")
    suspend fun revokeToken(
        @Field("token") token: String
    ): Response<ResponseBody>

    @GET("https://www.googleapis.com/oauth2/v2/userinfo")
    suspend fun getUserInfo(
        @Header("Authorization") bearer: String
    ): Response<GoogleUserInfoResponse>
}

interface GoogleDriveApi {
    @GET("drive/v3/about")
    suspend fun getAbout(
        @Header("Authorization") bearer: String,
        @Query("fields") fields: String = "storageQuota,user(displayName,emailAddress,photoLink)"
    ): Response<DriveAboutResponse>

    @GET("drive/v3/files")
    suspend fun listFiles(
        @Header("Authorization") bearer: String,
        @Query("q") query: String? = null,
        @Query("pageSize") pageSize: Int = 200,
        @Query("pageToken") pageToken: String? = null,
        @Query("spaces") spaces: String = "drive",
        @Query("fields") fields: String = "nextPageToken,files(id,name,mimeType,size,parents,webViewLink,thumbnailLink,md5Checksum,trashed,modifiedTime)"
    ): Response<DriveFileListResponse>

    @GET("drive/v3/changes/startPageToken")
    suspend fun getStartPageToken(
        @Header("Authorization") bearer: String
    ): Response<DriveStartPageTokenResponse>

    @GET("drive/v3/changes")
    suspend fun listChanges(
        @Header("Authorization") bearer: String,
        @Query("pageToken") pageToken: String,
        @Query("pageSize") pageSize: Int = 200,
        @Query("includeRemoved") includeRemoved: Boolean = true,
        @Query("spaces") spaces: String = "drive",
        @Query("fields") fields: String = "nextPageToken,newStartPageToken,changes(fileId,removed,file(id,name,mimeType,size,parents,webViewLink,thumbnailLink,md5Checksum,trashed,modifiedTime))"
    ): Response<DriveChangesResponse>

    @POST("drive/v3/files")
    suspend fun createFolder(
        @Header("Authorization") bearer: String,
        @Body body: DriveCreateFolderRequest,
        @Query("fields") fields: String = "id,name,mimeType,parents,trashed,modifiedTime"
    ): Response<DriveFileDto>

    @PATCH("drive/v3/files/{fileId}")
    suspend fun updateFile(
        @Header("Authorization") bearer: String,
        @Path("fileId") fileId: String,
        @Body body: DriveUpdateFileRequest,
        @Query("addParents") addParents: String? = null,
        @Query("removeParents") removeParents: String? = null,
        @Query("fields") fields: String = "id,name,mimeType,size,parents,webViewLink,thumbnailLink,md5Checksum,trashed,modifiedTime"
    ): Response<DriveFileDto>

    @DELETE("drive/v3/files/{fileId}")
    suspend fun deleteFilePermanently(
        @Header("Authorization") bearer: String,
        @Path("fileId") fileId: String
    ): Response<ResponseBody>

    @Streaming
    @GET("drive/v3/files/{fileId}")
    suspend fun downloadFile(
        @Header("Authorization") bearer: String,
        @Path("fileId") fileId: String,
        @Query("alt") alt: String = "media"
    ): Response<ResponseBody>

    @Streaming
    @GET("drive/v3/files/{fileId}/export")
    suspend fun exportGoogleDoc(
        @Header("Authorization") bearer: String,
        @Path("fileId") fileId: String,
        @Query("mimeType") mimeType: String
    ): Response<ResponseBody>
}
